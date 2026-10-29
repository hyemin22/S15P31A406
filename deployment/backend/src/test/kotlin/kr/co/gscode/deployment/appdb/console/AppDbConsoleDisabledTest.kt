package kr.co.gscode.deployment.appdb.console

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** 앱 DB 기능 플래그(`APP_DB_ENABLED`)가 꺼진 기본 설정에서는 상태만 「쓸 수 없음」으로 주고 실행하지 않습니다. */
@IntegrationTest
class AppDbConsoleDisabledTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var ownerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        ownerId =
            id(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'EMP-owner', 'owner@example.com', 'DEVELOPER') RETURNING member_id",
            )
        val templateId = id("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            id(
                "INSERT INTO app (name, type, category, owner_id, template_id, domain, status) " +
                    "VALUES ('weather', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'weather', 'DEVELOPING') RETURNING app_id",
            )
    }

    @AfterEach
    fun cleanUp() {
        listOf("app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `기능이 꺼져 있으면 상태는 쓸 수 없음이고 실행은 ERR-ADB-06이다`() {
        mockMvc
            .get("/api/v1/projects/$projectId/database") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.available") { value(false) }
                jsonPath("$.data.databases.length()") { value(2) }
                jsonPath("$.data.databases[0].exists") { value(false) }
            }
        mockMvc
            .post("/api/v1/projects/$projectId/database/dev/query") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"sql": "SELECT 1"}"""
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-ADB-06") }
            }
    }

    private fun id(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
