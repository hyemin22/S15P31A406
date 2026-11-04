package kr.co.gscode.deployment.manifest

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalPublisher
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.StageReport
import kr.co.gscode.deployment.jenkins.StageStatus
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 배포 정의 저장소 연동 통합 테스트입니다. 웹훅(HOOK-01)이 개발 배포를, 승인(APR-03)이 승격을 커밋하고, DEP-06이 Argo CD 반영을 읽습니다.
 * 커밋에 실패했을 때 요청의 DB 변경이 남지 않는지 보려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class DeployManifestFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val approvalPublisher: ApprovalPublisher,
) {
    private var ownerId = 0L
    private var reviewerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        store.reset()
        argoCd.reset()
        jenkins.reset()
        store.enabled = true
        // DEP-06은 실제 시계로 커밋 뒤 10분을 재므로, 커밋 시각을 지금으로 둡니다.
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('유류 재고 대시보드', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock') RETURNING app_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        store.reset()
        argoCd.reset()
        jenkins.reset()
        listOf("notification", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `성공한 빌드의 웹훅은 이미지를 기록하고 개발 주소에 배포하는 커밋을 남긴다`() {
        val id = DeploymentId.create(projectId)

        webhook(id, image("a")).andExpect { status { isNoContent() } }

        assertEquals(image("a"), appColumn("develop_image_name"))
        assertEquals(1, store.commits.size)
        assertEquals("dev:\n  release: ${id.value}\n", store.files["apps/oil-stock-$projectId/routing.yaml"])
        assertEquals(listOf("oil-stock-$projectId-routing"), argoCd.refreshed)
    }

    @Test
    fun `커밋에 실패하면 개발 배포 이미지를 기록하지 않고, Jenkins가 다시 보내지 않도록 204로 응답한다`() {
        store.failOnCommit = true

        webhook(DeploymentId.create(projectId), image("a")).andExpect { status { isNoContent() } }

        assertNull(appColumn("develop_image_name"))
        assertEquals(0, store.commits.size)
    }

    @Test
    fun `승인하면 심사한 release를 공개 주소로 승격하는 커밋을 남긴다`() {
        val id = DeploymentId.create(projectId)
        webhook(id, image("a")).andExpect { status { isNoContent() } }
        val publishRequestId = insertPublishRequest(image("a"))

        approve(publishRequestId).andExpect { status { isAccepted() } }

        assertEquals("APPROVED", requestStatus(publishRequestId))
        assertEquals("OPERATING", appColumn("status::text"))
        assertEquals("deploy: oil-stock-$projectId 승격 ${id.value}", store.commits.last().message)
        assertEquals(
            "dev:\n  release: ${id.value}\nprod:\n  release: ${id.value}\n",
            store.files["apps/oil-stock-$projectId/routing.yaml"],
        )
    }

    @Test
    fun `승격 커밋에 실패하면 승인을 승인 대기로 되돌려 다시 승인할 수 있다`() {
        webhook(DeploymentId.create(projectId), image("a")).andExpect { status { isNoContent() } }
        val publishRequestId = insertPublishRequest(image("a"))
        store.failOnCommit = true

        approve(publishRequestId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.status") { value("PROMOTING") }
        }

        assertEquals("PENDING", requestStatus(publishRequestId))
        assertNull(requestColumn(publishRequestId, "reviewer_id::text"))
        assertNull(requestColumn(publishRequestId, "closed_at::text"))
        assertNull(requestColumn(publishRequestId, "promotion_step::text"))
        assertEquals("DEVELOPING", appColumn("status::text"))
        assertNull(appColumn("deploy_image_name"))

        store.failOnCommit = false
        approve(publishRequestId).andExpect { status { isAccepted() } }
        assertEquals("APPROVED", requestStatus(publishRequestId))
        assertNull(requestColumn(publishRequestId, "promotion_step::text"))
        assertEquals("OPERATING", appColumn("status::text"))
    }

    @Test
    fun `반영 중에 배포 플랫폼이 다시 뜨면 앱 DB 전환이 아닌 승인은 승인 대기로 되돌리고 앱 DB 전환은 그대로 둔다`() {
        val publishRequestId = insertPublishRequest(image("a"))
        markPromoting(publishRequestId, "SWITCH_ROUTE")

        approvalPublisher.recover()

        assertEquals("PENDING", requestStatus(publishRequestId))
        assertNull(requestColumn(publishRequestId, "reviewer_id::text"))
        assertNull(requestColumn(publishRequestId, "promotion_step::text"))

        // 앱 DB 전환(공개 DB 몫을 예약하기 전 단계)은 AppDatabasePromoter가 정리합니다.
        markPromoting(publishRequestId, "RESERVE_SPACE")
        approvalPublisher.recover()
        assertEquals("PROMOTING", requestStatus(publishRequestId))
    }

    @Test
    fun `개발 주소의 release가 심사한 산출물이 아니면 ERR-DEP-09이고 승인하지 않는다`() {
        webhook(DeploymentId.create(projectId), image("a")).andExpect { status { isNoContent() } }
        val publishRequestId = insertPublishRequest(image("b"))

        approve(publishRequestId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-09") }
        }

        assertEquals("PENDING", requestStatus(publishRequestId))
        assertEquals(1, store.commits.size)
    }

    @Test
    fun `DEP-06은 Jenkins가 끝난 뒤 Argo CD가 그 커밋을 반영할 때까지 진행 중이고, 반영되면 성공이다`() {
        // release Degraded를 실패로 보는 유예(5분)는 지났고 시간 초과(10분)는 아직인 커밋입니다.
        store.now = OffsetDateTime.now().minusMinutes(6)
        val id = DeploymentId.create(projectId)
        webhook(id, image("a")).andExpect { status { isNoContent() } }
        jenkins.putRun("oil-stock-$projectId", id.value, succeededRun())

        pipeline(id).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("IN_PROGRESS") }
            jsonPath("$.data.stages[*].name") { value(contains("Verify", "Build", "Push Image", "Deploy Dev")) }
            jsonPath("$.data.stages[3].status") { value("IN_PROGRESS") }
        }

        val head = checkNotNull(store.head)
        argoCd.applications["oil-stock-$projectId-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications[AppDirectoryName.release(projectId, id)] = ArgoApplication("Synced", head, "Healthy")

        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("SUCCEEDED") }
            jsonPath("$.data.failedStage") { value(null) }
            jsonPath("$.data.stages[3].status") { value("SUCCESS") }
        }

        argoCd.applications[AppDirectoryName.release(projectId, id)] = ArgoApplication("Synced", head, "Degraded")

        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.failedStage") { value("Deploy Dev") }
            jsonPath("$.data.stages[3].status") { value("FAILURE") }
        }
    }

    @Test
    fun `DEP-06은 배포 정의를 커밋하지 않은 성공 빌드를 성공으로 두고 개발 배포 단계는 NOT_RUN이다`() {
        val id = DeploymentId.create(projectId)
        jenkins.putRun("oil-stock-$projectId", id.value, succeededRun())

        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("SUCCEEDED") }
            jsonPath("$.data.stages[3].name") { value("Deploy Dev") }
            jsonPath("$.data.stages[3].status") { value("NOT_RUN") }
        }
    }

    /** 더미 파이프라인처럼 Jenkins에도 `Deploy Dev` 단계가 있으면 플랫폼의 결과로 바꿉니다. */
    private fun succeededRun() =
        PipelineRun(
            status = PipelineStatus.SUCCEEDED,
            buildNumber = 1,
            report =
                PipelineReport(
                    imageName = image("a"),
                    stages =
                        listOf(
                            StageReport("Verify", StageStatus.SUCCESS, 1000),
                            StageReport("Build", StageStatus.SUCCESS, 1000),
                            StageReport("Push Image", StageStatus.SUCCESS, 1000),
                            StageReport("Deploy Dev", StageStatus.SUCCESS, 1000),
                        ),
                ),
        )

    private fun webhook(
        id: DeploymentId,
        imageName: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
            contentType = MediaType.APPLICATION_JSON
            content =
                """{"requestId": "${id.value}", "projectId": $projectId, "result": "SUCCESS", "buildNumber": 1, "imageName": "$imageName"}"""
        }

    private fun approve(publishRequestId: Long): ResultActionsDsl =
        mockMvc.post("/api/v1/approvals/$publishRequestId/approve") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
        }

    private fun pipeline(id: DeploymentId): ResultActionsDsl =
        mockMvc.get("/api/v1/deployments/${id.value}/pipeline") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
        }

    private fun image(digestFill: String) = "registry.example.com/apps/oil-stock-$projectId@sha256:${digestFill.repeat(64)}"

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun requestStatus(publishRequestId: Long): String? = requestColumn(publishRequestId, "status::text")

    private fun requestColumn(
        publishRequestId: Long,
        column: String,
    ): String? =
        jdbcTemplate.queryForObject(
            "SELECT $column FROM publish_request WHERE publish_request_id = ?",
            String::class.java,
            publishRequestId,
        )

    private fun insertPublishRequest(imageName: String): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
            VALUES ($projectId, $ownerId, '$imageName', '첫 공개 배포', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id
            """.trimIndent(),
        )

    private fun markPromoting(
        publishRequestId: Long,
        step: String,
    ) {
        jdbcTemplate.update(
            "UPDATE publish_request SET status = 'PROMOTING', reviewer_id = ?, closed_at = now(), " +
                "promotion_step = ?::promotion_step, promotion_step_at = now() WHERE publish_request_id = ?",
            reviewerId,
            step,
            publishRequestId,
        )
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /** release Application 이름입니다. ApplicationSet과 같은 규칙([AppDirectory.releaseApplication])입니다. */
    private object AppDirectoryName {
        fun release(
            projectId: Long,
            id: DeploymentId,
        ): String {
            val digest =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(id.value.toByteArray())
            return "oil-stock-$projectId-r${digest.joinToString("") { "%02x".format(it) }.take(10)}"
        }
    }
}
