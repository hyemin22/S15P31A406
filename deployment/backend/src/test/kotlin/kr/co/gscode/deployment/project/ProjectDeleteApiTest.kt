package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.staticfile.FakeStaticFileStore
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PROJ-09 프로젝트 삭제 통합 테스트입니다. 배포 정의 저장소와 정적 앱 파일은 가짜 저장소로 확인합니다.
 * 지우다 실패하면 앱 상태가 그대로인지 보려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class ProjectDeleteApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val staticFiles: FakeStaticFileStore,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private val appDir: String
        get() = "oil-stock-$projectId"

    @BeforeEach
    fun setUp() {
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        gitLab.addProject("templates/frontend")
        gitLab.addProject(REPO)
        manifests.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, status, develop_image_name, repo_url)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'OPERATING', 'registry/apps/x@sha256:1', '$REPO')
                RETURNING app_id
                """.trimIndent(),
            )
        listOf("app.yaml", "routing.yaml", "releases/$projectId-a/values.yaml").forEach { manifests.files["apps/$appDir/$it"] = "x" }
        manifests.files["apps/other-app-999/app.yaml"] = "x"
        staticFiles.keys += "$appDir/sha256-a/index.html"
        staticFiles.keys += "oil-stock-${projectId}0/sha256-b/index.html"
    }

    @AfterEach
    fun cleanUp() {
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        jdbcTemplate.execute("TRUNCATE lifecycle_event")
        listOf("app_db_recovery", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `담당 현업자가 삭제하면 배포 정의, 정적 앱 파일, 저장소를 지우고 앱을 폐기한다`() {
        delete(ownerId).andExpect {
            status { isNoContent() }
            content { string("") }
        }

        assertEquals("DISPOSED", appStatus())
        assertTrue(manifests.files.keys.none { it.startsWith("apps/$appDir/") })
        assertTrue(manifests.files.containsKey("apps/other-app-999/app.yaml"))
        assertEquals("deploy: $appDir 앱 삭제", manifests.commits.single().message)
        assertEquals(listOf(appDir), staticFiles.deleted)
        assertEquals(setOf("oil-stock-${projectId}0/sha256-b/index.html"), staticFiles.keys.toSet())
        assertEquals(listOf(REPO), gitLab.deleted)
        assertTrue(!gitLab.exists(REPO))

        // 폐기한 앱은 다시 지울 수도, 조회할 수도 없고 목록에서도 빠집니다.
        delete(ownerId).andExpect { error(404, "ERR-PROJ-01") }
        mockMvc
            .get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { error(404, "ERR-PROJ-01") }
        mockMvc
            .get("/api/v1/dashboard/me") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { jsonPath("$.data.summary.total") { value(0) } }
    }

    @Test
    fun `삭제한 뒤 도착한 웹훅은 배포 정의를 다시 만들지 않는다`() {
        delete(ownerId).andExpect { status { isNoContent() } }
        val commits = manifests.commits.size

        mockMvc
            .post("/api/v1/webhooks/jenkins") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {"requestId": "${DeploymentId.create(projectId).value}", "projectId": $projectId, "result": "SUCCESS",
                     "buildNumber": 2, "imageName": "registry/apps/$appDir@sha256:${"c".repeat(64)}"}
                    """.trimIndent()
            }.andExpect { status { isNoContent() } }

        assertEquals(commits, manifests.commits.size)
        assertTrue(manifests.files.keys.none { it.startsWith("apps/$appDir/") })
    }

    @Test
    fun `다른 회원은 지울 수 없고 관리자는 지울 수 있다`() {
        delete(otherId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals("OPERATING", appStatus())

        delete(adminId).andExpect { status { isNoContent() } }
        assertEquals("DISPOSED", appStatus())
    }

    @Test
    fun `승인 대기 요청은 취소하고 전용 리소스를 삭제하며 감사 이력을 보존한다`() {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log) VALUES (?, ?, 'registry/apps/x@sha256:1', '변경')",
            projectId,
            ownerId,
        )

        delete(ownerId).andExpect { status { isNoContent() } }

        assertEquals("DISPOSED", appStatus())
        assertEquals(
            "CANCELED",
            jdbcTemplate.queryForObject("SELECT status::text FROM publish_request WHERE app_id=?", String::class.java, projectId),
        )
        assertEquals(
            1,
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM lifecycle_event WHERE app_id=? AND event_type='PURGED'",
                Int::class.java,
                projectId,
            ),
        )
    }

    @Test
    fun `자원을 지우다 실패하면 502로 응답하고 앱은 그대로 두며 다시 요청하면 남은 것을 지운다`() {
        staticFiles.failOnDelete = true

        delete(ownerId).andExpect { error(502, "ERR-COMMON-07") }
        assertEquals("OPERATING", appStatus())

        staticFiles.failOnDelete = false
        delete(ownerId).andExpect { status { isNoContent() } }
        assertEquals("DISPOSED", appStatus())
        assertEquals(1, manifests.commits.size)
        assertTrue(staticFiles.keys.none { it.startsWith("$appDir/") })
    }

    @Test
    fun `저장소를 지우지 못하면 502로 응답하고 앱은 그대로 둔다`() {
        gitLab.failOnDelete = true

        delete(ownerId).andExpect { error(502, "ERR-COMMON-07") }
        assertEquals("OPERATING", appStatus())

        gitLab.failOnDelete = false
        delete(ownerId).andExpect { status { isNoContent() } }
        assertEquals(listOf(REPO), gitLab.deleted)
    }

    @Test
    fun `삭제한 앱의 이름과 도메인으로 새 앱을 만들 수 있다`() {
        delete(ownerId).andExpect { status { isNoContent() } }

        mockMvc
            .post("/api/v1/projects") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"name": "유류 재고", "domain": "oil-stock", "type": "STATIC_WEBSITE", "category": "DASHBOARD", "templateId": $templateId}"""
            }.andExpect { status { isCreated() } }
    }

    private fun delete(asMember: Long): ResultActionsDsl =
        mockMvc.delete("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember)) }

    private fun appStatus(): String? = jdbcTemplate.queryForObject("SELECT status FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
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

    private companion object {
        const val REPO = "gscode-apps/oil-stock-20261001090000"
    }
}
