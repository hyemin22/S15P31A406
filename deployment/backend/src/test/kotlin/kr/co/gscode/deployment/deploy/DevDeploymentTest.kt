package kr.co.gscode.deployment.deploy

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.service.DevDeploymentService
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.PipelineTriggerRequest
import kr.co.gscode.deployment.jenkins.StageReport
import kr.co.gscode.deployment.jenkins.StageStatus
import kr.co.gscode.deployment.project.domain.AppType
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 개발 배포 실행(DevDeploymentService.start)과 DEP-06 통합 테스트입니다. Jenkins와 GitLab은 [FakeJenkinsClient]·[FakeGitLabClient]로 바꿉니다(test 프로필: GitLab gitlab.example.com). */
@IntegrationTest
@Transactional
class DevDeploymentTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val devDeploymentService: DevDeploymentService,
    @Autowired private val entityManager: EntityManager,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        jenkins.reset()
        gitLab.reset()
        gitLab.addProject(
            "gscode-apps/oil-stock",
            listOf(
                branch("main", "2026-10-19T10:00:00+09:00", isDefault = true),
                branch("feature/login", "2026-10-20T10:00:00+09:00"),
            ),
        )
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'gscode-apps/oil-stock')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @Test
    fun `소유자가 개발 배포를 시작하면 앱 Job 이름과 Clone 주소, 요청자를 넘겨 Jenkins를 실행한다`() {
        val started = devDeploymentService.start(ownerId, projectId, "feature/login")

        val id = assertNotNull(DeploymentId.parse(started.deploymentId))
        assertEquals(projectId, id.projectId)
        assertEquals(PipelineStatus.QUEUED, started.status)
        assertEquals(
            listOf(
                PipelineTriggerRequest(
                    appJob = "oil-stock-$projectId",
                    requestId = started.deploymentId,
                    projectId = projectId,
                    requesterId = ownerId,
                    repoUrl = "https://gitlab.example.com/gscode-apps/oil-stock.git",
                    gitRef = "feature/login",
                    appType = AppType.FE_ONLY,
                ),
            ),
            jenkins.triggered,
        )
    }

    @Test
    fun `소유자가 아니거나 저장소가 없거나 프로젝트가 없으면 실행하지 않는다`() {
        assertErrorCode(ErrorCode.FORBIDDEN) { devDeploymentService.start(otherId, projectId, "main") }
        assertErrorCode(ErrorCode.FORBIDDEN) { devDeploymentService.start(adminId, projectId, "main") }
        assertErrorCode(ErrorCode.PROJECT_NOT_FOUND) { devDeploymentService.start(ownerId, 999_999, "main") }
        jdbcTemplate.update("UPDATE app SET repo_url = NULL WHERE app_id = ?", projectId)
        entityManager.clear()
        assertErrorCode(ErrorCode.REPO_NOT_LINKED) { devDeploymentService.start(ownerId, projectId, "main") }

        assertTrue(jenkins.triggered.isEmpty())
    }

    @Test
    fun `커밋 SHA로도 배포하고, 저장소에 없는 브랜치·커밋이면 ERR-DEP-02다`() {
        devDeploymentService.start(ownerId, projectId, "feature/login-0123456")

        assertErrorCode(ErrorCode.GIT_REF_NOT_FOUND) { devDeploymentService.start(ownerId, projectId, "missing-branch") }
        assertEquals(listOf("feature/login-0123456"), jenkins.triggered.map { it.gitRef })
    }

    @Test
    fun `공개 심사 중이면 ERR-DEP-08이고 실행하지 않는다`() {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log) VALUES (?, ?, 'gscode/oil-stock:1', '심사 중')",
            projectId,
            ownerId,
        )

        assertErrorCode(ErrorCode.DEV_DEPLOY_BLOCKED_BY_REVIEW) { devDeploymentService.start(ownerId, projectId, "main") }
        assertTrue(jenkins.triggered.isEmpty())

        jdbcTemplate.update("UPDATE publish_request SET status = 'CANCELED' WHERE app_id = ?", projectId)
        devDeploymentService.start(ownerId, projectId, "main")
        assertEquals(1, jenkins.triggered.size)
    }

    @Test
    fun `DEP-06 끝난 배포는 단계별 결과와 처음 실패한 단계를 돌려준다`() {
        val deploymentId = DeploymentId.create(projectId).value
        jenkins.putRun(
            "oil-stock-$projectId",
            deploymentId,
            PipelineRun(
                status = PipelineStatus.FAILED,
                buildNumber = 12,
                startedAt = OffsetDateTime.parse("2026-10-20T01:00:00Z"),
                durationMs = 9590,
                gitRef = "main",
                report =
                    PipelineReport(
                        commitSha = "abc1234",
                        imageName = null,
                        stages =
                            listOf(
                                StageReport("Verify", StageStatus.SUCCESS, 1000),
                                StageReport("Build", StageStatus.FAILURE, 2000),
                                StageReport("Test", StageStatus.NOT_RUN, null),
                            ),
                    ),
            ),
        )

        pipeline(ownerId, deploymentId).andExpect {
            status { isOk() }
            jsonPath("$.data.deploymentId") { value(deploymentId) }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.gitRef") { value("main") }
            jsonPath("$.data.commitSha") { value("abc1234") }
            jsonPath("$.data.buildNumber") { value(12) }
            jsonPath("$.data.startedAt") { value("2026-10-20T10:00:00+09:00") }
            jsonPath("$.data.durationMs") { value(9590) }
            jsonPath("$.data.failedStage") { value("Build") }
            jsonPath("$.data.stages[*].name") { value(contains("Verify", "Build", "Test")) }
            jsonPath("$.data.stages[*].status") { value(contains("SUCCESS", "FAILURE", "NOT_RUN")) }
            jsonPath("$.data.stages[2].durationMs") { value(null) }
        }
    }

    @Test
    fun `DEP-06·09 다른 직원은 남의 앱 배포 ID로 결과·실패 사유를 보지 못하고 관리자는 본다`() {
        val deploymentId = DeploymentId.create(projectId).value
        jenkins.putRun("oil-stock-$projectId", deploymentId, PipelineRun(PipelineStatus.FAILED))

        pipeline(otherId, deploymentId).andExpect { error(403, "ERR-COMMON-03") }
        failure(otherId, deploymentId).andExpect { error(403, "ERR-COMMON-03") }
        assertErrorCode(ErrorCode.FORBIDDEN) { devDeploymentService.pipeline(otherId, deploymentId) }
        assertErrorCode(ErrorCode.FORBIDDEN) { devDeploymentService.failure(otherId, deploymentId) }

        pipeline(adminId, deploymentId).andExpect { status { isOk() } }
        failure(adminId, deploymentId).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("FAILED") }
        }
        failure(ownerId, deploymentId).andExpect { status { isOk() } }
    }

    @Test
    fun `DEP-06 시작 전인 배포는 단계 없이 QUEUED다`() {
        val deploymentId = DeploymentId.create(projectId).value
        jenkins.putRun("oil-stock-$projectId", deploymentId, PipelineRun(PipelineStatus.QUEUED))

        pipeline(ownerId, deploymentId).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("QUEUED") }
            jsonPath("$.data.buildNumber") { value(null) }
            jsonPath("$.data.failedStage") { value(null) }
            jsonPath("$.data.stages") { isEmpty() }
        }
    }

    @Test
    fun `DEP-06 형식이 틀리거나 앱이나 Jenkins 실행이 없는 배포 ID는 ERR-DEP-01이다`() {
        pipeline(ownerId, "not-a-deployment").andExpect { error(404, "ERR-DEP-01") }
        pipeline(ownerId, DeploymentId.create(999_999).value).andExpect { error(404, "ERR-DEP-01") }
        pipeline(ownerId, DeploymentId.create(projectId).value).andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `DEP-06 토큰이 없으면 ERR-COMMON-02다`() {
        mockMvc.get("/api/v1/deployments/${DeploymentId.create(projectId)}/pipeline").andExpect { error(401, "ERR-COMMON-02") }
    }

    private fun pipeline(
        memberId: Long,
        deploymentId: String,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/deployments/$deploymentId/pipeline") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun failure(
        memberId: Long,
        deploymentId: String,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/deployments/$deploymentId/failure") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun assertErrorCode(
        expected: ErrorCode,
        block: () -> Unit,
    ) {
        assertEquals(expected, assertFailsWith<BusinessException> { block() }.errorCode)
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
}
