package kr.co.gscode.deployment.deploy

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** DEP-01 개발 배포 요청과 DEP-02 공개 배포 요청 통합 테스트입니다. Jenkins와 GitLab은 가짜로 바꿉니다. */
@IntegrationTest
@Transactional
class ProjectDeploymentApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val entityManager: EntityManager,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var projectId = 0L
    private var dataSourceId = 0L

    @BeforeEach
    fun setUp() {
        jenkins.reset()
        gitLab.reset()
        gitLab.addProject("gscode-apps/oil-stock", listOf(branch("main", "2026-10-19T10:00:00+09:00", isDefault = true)))
        ownerId = insertMember("owner")
        otherId = insertMember("other")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, develop_image_name)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'gscode-apps/oil-stock',
                        'gscode/oil-stock:12')
                RETURNING app_id
                """.trimIndent(),
            )
        dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name)
                VALUES ('ATHENA_TABLE', 'mart.sales_daily', '{READ}', '일별 판매 실적') RETURNING data_source_id
                """.trimIndent(),
            )
    }

    @Test
    fun `DEP-01 개발 배포를 요청하면 202와 배포 ID를 돌려주고 Jenkins를 실행한다`() {
        dev(ownerId, """{"gitRef": " main "}""").andExpect {
            status { isAccepted() }
            jsonPath("$.data.deploymentId") { isNotEmpty() }
            jsonPath("$.data.status") { value("QUEUED") }
        }
        assertEquals(listOf("main"), jenkins.triggered.map { it.gitRef })
    }

    @Test
    fun `DEP-01 브랜치가 없거나 빈 값이면 실패하고 실행하지 않는다`() {
        dev(ownerId, """{"gitRef": "missing"}""").andExpect { error(404, "ERR-DEP-02") }
        dev(ownerId, """{"gitRef": " "}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("gitRef") }
        }
        dev(otherId, """{"gitRef": "main"}""").andExpect { error(403, "ERR-COMMON-03") }
        assertTrue(jenkins.triggered.isEmpty())
    }

    @Test
    fun `DEP-02 개발 환경의 이미지로 공개 배포를 요청하면 승인 대기로 저장한다`() {
        release(ownerId, releaseBody(dataSourceIds = "[$dataSourceId, $dataSourceId]")).andExpect {
            status { isAccepted() }
            jsonPath("$.data.publishRequestId") { isNumber() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.status") { value("PENDING") }
            jsonPath("$.data.imageName") { value("gscode/oil-stock:12") }
            jsonPath("$.data.dataSourceIds") { value(contains(dataSourceId.toInt())) }
            jsonPath("$.data.requestedAt") { isNotEmpty() }
        }

        entityManager.flush()
        val saved =
            jdbcTemplate.queryForMap(
                "SELECT status::text AS status, requester_id, image_name, change_log FROM publish_request WHERE app_id = ?",
                projectId,
            )
        assertEquals(
            mapOf("status" to "PENDING", "requester_id" to ownerId, "image_name" to "gscode/oil-stock:12", "change_log" to "로그인 추가"),
            saved,
        )
        assertEquals(
            listOf(dataSourceId),
            jdbcTemplate.queryForList("SELECT data_source_id FROM publish_request_data_source", Long::class.java),
        )
    }

    @Test
    fun `DEP-02 승인 대기 요청이 이미 있으면 ERR-DEP-03이고, 끝난 뒤에는 다시 요청할 수 있다`() {
        release(ownerId, releaseBody()).andExpect { status { isAccepted() } }

        release(ownerId, releaseBody()).andExpect { error(409, "ERR-DEP-03") }

        entityManager.flush()
        jdbcTemplate.update("UPDATE publish_request SET status = 'REJECTED' WHERE app_id = ?", projectId)
        entityManager.clear()
        release(ownerId, releaseBody()).andExpect { status { isAccepted() } }
    }

    @Test
    fun `DEP-02 개발 환경에 떠 있지 않은 이미지는 ERR-DEP-09다`() {
        release(ownerId, releaseBody(imageName = "gscode/oil-stock:11")).andExpect { error(409, "ERR-DEP-09") }

        jdbcTemplate.update("UPDATE app SET develop_image_name = NULL WHERE app_id = ?", projectId)
        entityManager.clear()
        release(ownerId, releaseBody()).andExpect { error(409, "ERR-DEP-09") }
    }

    @Test
    fun `DEP-02 이미 공개된 이미지와 같으면 ERR-DEP-10이다`() {
        jdbcTemplate.update("UPDATE app SET deploy_image_name = develop_image_name, status = 'OPERATING' WHERE app_id = ?", projectId)
        entityManager.clear()

        release(ownerId, releaseBody()).andExpect { error(409, "ERR-DEP-10") }
    }

    @Test
    fun `DEP-02 소유자만 요청할 수 있고, 없는 데이터 소스나 빈 값은 받지 않는다`() {
        release(otherId, releaseBody()).andExpect { error(403, "ERR-COMMON-03") }
        release(ownerId, releaseBody(dataSourceIds = "[999999]")).andExpect { error(404, "ERR-PROJ-05") }
        release(ownerId, """{"imageName": "gscode/oil-stock:12", "changeLog": " "}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("changeLog") }
        }
        mockMvc
            .post("/api/v1/projects/999999/deployments/release") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content = releaseBody()
            }.andExpect { error(404, "ERR-PROJ-01") }

        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM publish_request", Int::class.java))
    }

    @Test
    fun `공개 심사 중에는 개발 배포를 요청할 수 없다`() {
        release(ownerId, releaseBody()).andExpect { status { isAccepted() } }

        dev(ownerId, """{"gitRef": "main"}""").andExpect { error(409, "ERR-DEP-08") }
        assertTrue(jenkins.triggered.isEmpty())
    }

    @Test
    fun `보관된 앱이나 운영 관리가 정리 중인 앱에는 개발 배포와 공개 배포 요청을 받지 않는다`() {
        jdbcTemplate.update("UPDATE app SET status = 'ARCHIVED' WHERE app_id = ?", projectId)
        // JDBC로 바꾼 상태를 다시 읽도록 테스트 트랜잭션에 올라간 엔티티를 비운다(실제 요청은 요청마다 트랜잭션이 따로임).
        entityManager.clear()
        dev(ownerId, """{"gitRef": "main"}""").andExpect { error(409, "ERR-SVC-01") }
        release(ownerId, releaseBody()).andExpect { error(409, "ERR-SVC-01") }

        // 상태가 아직 가동 중이어도 중지 작업이 진행 중이면 받지 않고, 작업이 실패로 끝나면 다시 받는다.
        jdbcTemplate.update("UPDATE app SET status = 'DEVELOPING' WHERE app_id = ?", projectId)
        entityManager.clear()
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOP_STARTED')", projectId)
        dev(ownerId, """{"gitRef": "main"}""").andExpect { error(409, "ERR-SVC-01") }
        release(ownerId, releaseBody()).andExpect { error(409, "ERR-SVC-01") }
        assertTrue(jenkins.triggered.isEmpty())

        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type, failed_step) VALUES (?, 'STOP_FAILED', 'BACKUP')", projectId)
        dev(ownerId, """{"gitRef": "main"}""").andExpect { status { isAccepted() } }
    }

    @Test
    fun `중지를 마친 앱은 개발 배포를 받고 마지막 사용 일시를 남겨 삭제 예정일을 미룬다`() {
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOPPED')", projectId)
        jdbcTemplate.update(
            "UPDATE app SET status = 'STOPPED', last_accessed_at = now() - interval '40 days' WHERE app_id = ?",
            projectId,
        )
        entityManager.clear()

        dev(ownerId, """{"gitRef": "main"}""").andExpect { status { isAccepted() } }

        assertEquals(listOf("main"), jenkins.triggered.map { it.gitRef })
        entityManager.flush()
        assertEquals(
            true,
            jdbcTemplate.queryForObject(
                "SELECT last_accessed_at > now() - interval '1 minute' FROM app WHERE app_id = ?",
                Boolean::class.java,
                projectId,
            ),
        )
        assertEquals("STOPPED", jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, projectId))

        // 운영 관리 작업(삭제 등)이 진행 중이면 다시 받지 않습니다.
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'DISPOSE_STARTED')", projectId)
        entityManager.clear()
        dev(ownerId, """{"gitRef": "main"}""").andExpect { error(409, "ERR-SVC-01") }
    }

    @Test
    fun `폐기된 앱은 개발 배포와 공개 배포 요청을 받지 않는다`() {
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED' WHERE app_id = ?", projectId)
        entityManager.clear()
        dev(ownerId, """{"gitRef": "main"}""").andExpect { error(404, "ERR-PROJ-01") }
        release(ownerId, releaseBody()).andExpect { error(404, "ERR-PROJ-01") }
        assertTrue(jenkins.triggered.isEmpty())
    }

    private fun releaseBody(
        imageName: String = "gscode/oil-stock:12",
        dataSourceIds: String = "[]",
    ) = """{"imageName": "$imageName", "changeLog": " 로그인 추가 ", "dataSourceIds": $dataSourceIds}"""

    private fun dev(
        memberId: Long,
        body: String,
    ): ResultActionsDsl = post("dev", memberId, body)

    private fun release(
        memberId: Long,
        body: String,
    ): ResultActionsDsl = post("release", memberId, body)

    private fun post(
        type: String,
        memberId: Long,
        body: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/deployments/$type") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun insertMember(name: String): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email)
            VALUES ('$name', 'sso-$name', '$name@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
