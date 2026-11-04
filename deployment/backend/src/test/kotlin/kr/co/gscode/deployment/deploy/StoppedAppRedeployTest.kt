package kr.co.gscode.deployment.deploy

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalPublisher
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.securityscan.SecurityScanTestData.passSecurityScan
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 중지된 앱의 수정·재배포(S15P31A406-399) 통합 테스트입니다. 중지를 마친 앱은 확인용 배포를 받아 확인용 주소만 다시 띄우고,
 * 공개 주소의 release는 멈춘 채 둡니다. 중지 뒤 다시 배포하지 않았으면 공개 요청을 받지 않고, 담당자에게 중단 사유와 삭제 예정일을 보여 줍니다.
 * 코드를 고치지 않아 공개된 버전과 같은 버전이면 승인할 때 기존 공개 release를 다시 켭니다(S15P31A406-423).
 */
@IntegrationTest
@Transactional
class StoppedAppRedeployTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val approvalPublisher: ApprovalPublisher,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private val directory: String
        get() = "apps/oil-stock-$projectId"
    private val stopped: String
        get() = "release: $projectId-r0\nnamespace: app-$projectId\nimage: ${image("0")}\nreplicas: 0\n"

    @BeforeEach
    fun setUp() {
        store.reset()
        jenkins.reset()
        gitLab.reset()
        gitLab.addProject("gscode-apps/oil-stock", listOf(branch("main", "2026-10-19T10:00:00+09:00", isDefault = true)))
        store.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, status)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'gscode-apps/oil-stock', 'STOPPED')
                RETURNING app_id
                """.trimIndent(),
            )
        // 1년 전에 만든 앱입니다.
        jdbcTemplate.update(
            "UPDATE app SET develop_image_name = ?, deploy_image_name = ?, created_at = now() - interval '365 days' WHERE app_id = ?",
            image("0"),
            image("0"),
            projectId,
        )
        // 승인 직후 중지돼 개발·공개 주소가 같은 release를 가리키고, 그 release는 멈춰 있습니다.
        store.files["$directory/routing.yaml"] = "dev:\n  release: $projectId-r0\nprod:\n  release: $projectId-r0\n"
        store.files["$directory/releases/$projectId-r0/values.yaml"] = stopped
        // 관리자가 200일 전에 중단했습니다.
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, detail, created_at) " +
                "VALUES (?, 'STOP_STARTED', ?, '로그인 오류', now() - interval '200 days')",
            projectId,
            adminId,
        )
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, created_at) VALUES (?, 'STOPPED', ?, now() - interval '200 days')",
            projectId,
            adminId,
        )
    }

    @Test
    fun `중지된 앱의 확인용 배포는 새 release로 확인용 주소만 띄우고 공개 주소의 release는 멈춘 채 둔다`() {
        val id = requestDev()

        jenkinsWebhook(id, image("a")).andExpect { status { isNoContent() } }

        entityManager.flush()
        assertEquals(image("a"), appColumn("develop_image_name"))
        assertEquals(image("0"), appColumn("deploy_image_name"))
        assertEquals("STOPPED", appColumn("status::text"))
        assertEquals("dev:\n  release: ${id.value}\nprod:\n  release: $projectId-r0\n", store.files["$directory/routing.yaml"])
        assertEquals(stopped, store.files["$directory/releases/$projectId-r0/values.yaml"])
        assertEquals(false, store.files["$directory/releases/${id.value}/values.yaml"].orEmpty().contains("replicas"))
    }

    @Test
    fun `중지 뒤 확인용 배포를 하지 않았으면 공개 요청을 받지 않고 다시 배포하면 받는다`() {
        jdbcTemplate.update("UPDATE app SET develop_image_name = ? WHERE app_id = ?", image("b"), projectId)
        store.files["$directory/routing.yaml"] = "dev:\n  release: $projectId-r1\nprod:\n  release: $projectId-r0\n"
        store.files["$directory/releases/$projectId-r1/values.yaml"] =
            "release: $projectId-r1\nnamespace: app-$projectId\nimage: ${image("b")}\nreplicas: 0\n"
        entityManager.clear()
        release(image("b")).andExpect { error(409, "ERR-DEP-14") }

        val id = requestDev()
        jenkinsWebhook(id, image("a")).andExpect { status { isNoContent() } }
        detail(ownerId).andExpect { jsonPath("$.data.stop.redeployed") { value(true) } }
        release(image("a")).andExpect { status { isAccepted() } }
    }

    @Test
    fun `코드를 고치지 않고 같은 버전으로 다시 배포해 공개 요청하면 받고, 승인하면 기존 공개 release를 다시 켜 운영한다`() {
        val reviewerId = insertMember("reviewer", "REVIEWER")
        val id = requestDev()
        jenkinsWebhook(id, image("0")).andExpect { status { isNoContent() } }
        entityManager.flush()
        assertEquals(image("0"), appColumn("develop_image_name"))
        assertEquals(image("0"), appColumn("deploy_image_name"))

        release(image("0")).andExpect { status { isAccepted() } }
        entityManager.flush()
        val publishRequestId = queryForId("SELECT max(publish_request_id) FROM publish_request WHERE app_id = $projectId")
        // 중단된 앱의 공개 요청은 관리자에게 복구 요청으로 알립니다(S15P31A406-444).
        assertEquals(
            listOf(mapOf("recipient_id" to adminId, "title" to "「유류 재고 대시보드」 복구 요청", "url" to "/approvals/$publishRequestId")),
            jdbcTemplate.queryForList("SELECT recipient_id, title, url FROM notification"),
        )
        val commitsBefore = store.commits.size
        jdbcTemplate.passSecurityScan(publishRequestId)
        entityManager.clear()
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId, setOf(PlatformRole.REVIEWER)))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.status") { value("PROMOTING") }
            }
        // 테스트 트랜잭션 안의 승인은 커밋되지 않아 반영이 시작되지 않으므로 직접 반영합니다.
        approvalPublisher.publish(publishRequestId)

        entityManager.flush()
        assertEquals("OPERATING", appColumn("status::text"))
        assertEquals(image("0"), appColumn("deploy_image_name"))
        // 공개 주소는 승격하지 않고 중지 전 release를 그대로 가리키며, 그 release만 다시 켭니다.
        assertEquals("dev:\n  release: ${id.value}\nprod:\n  release: $projectId-r0\n", store.files["$directory/routing.yaml"])
        val prodRelease = checkNotNull(ReleaseManifest.parse(store.files["$directory/releases/$projectId-r0/values.yaml"]))
        assertEquals(image("0"), prodRelease.reference)
        assertNull(prodRelease.replicas, "멈췄던 공개 release를 다시 켭니다.")
        assertEquals(commitsBefore + 1, store.commits.size)
        assertEquals("deploy: oil-stock-$projectId prod 실행 재개 $projectId-r0", store.commits.last().message)
        val days =
            jdbcTemplate.queryForObject(
                "SELECT round(extract(epoch FROM expires_at - now()) / 86400)::int FROM app WHERE app_id = ?",
                Int::class.java,
                projectId,
            )
        assertEquals(30, days)
    }

    @Test
    fun `앱 상세는 담당자와 관리자에게 중단 사유와 삭제 예정일을 보여 주고 확인용 배포를 하면 삭제 예정일이 미뤄진다`() {
        detail(ownerId).andExpect {
            jsonPath("$.data.status") { value("STOPPED") }
            jsonPath("$.data.stop.byAdmin") { value(true) }
            jsonPath("$.data.stop.reason") { value("로그인 오류") }
            jsonPath("$.data.stop.redeployed") { value(false) }
        }
        detail(otherId).andExpect { jsonPath("$.data.stop") { value(null) } }
        // 중단 90일이 지났고 삭제 예고 전이라 오늘 예고하면 7일 뒤가 삭제 예정일입니다.
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        detail(ownerId).andExpect { jsonPath("$.data.stop.disposeOn") { value(today.plusDays(7).toString()) } }

        // 중단 중에 확인용 배포를 하면 그날 + 90일로 미뤄집니다.
        requestDev()

        detail(adminId, PlatformRole.ADMIN).andExpect {
            jsonPath("$.data.stop.byAdmin") { value(true) }
            jsonPath("$.data.stop.disposeOn") { value(today.plusDays(90).toString()) }
        }
    }

    private fun requestDev(): DeploymentId {
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/dev") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"gitRef": "main"}"""
            }.andExpect { status { isAccepted() } }
        entityManager.flush()
        return checkNotNull(DeploymentId.parse(checkNotNull(appColumn("develop_deployment_id"))))
    }

    private fun release(imageName: String): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/deployments/release") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
            contentType = MediaType.APPLICATION_JSON
            content = """{"imageName": "$imageName", "changeLog": "로그인 오류 수정", "dataSourceIds": [], "accessScope": {"companyWide": true}}"""
        }

    private fun detail(
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(role)))
        }

    private fun jenkinsWebhook(
        id: DeploymentId,
        imageName: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {"requestId": "${id.value}", "projectId": $projectId, "result": "SUCCESS", "buildNumber": 1, "imageName": "$imageName"}
                """.trimIndent()
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun image(digestFill: String) = "registry.example.com/apps/oil-stock-$projectId@sha256:${digestFill.repeat(64)}"

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            "INSERT INTO member (name, sso_subject, email, role) VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id",
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
