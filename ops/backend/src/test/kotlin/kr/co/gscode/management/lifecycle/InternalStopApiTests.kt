package kr.co.gscode.management.lifecycle

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.global.auth.TestOpsInternalTokens
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import kotlin.test.assertEquals

/** 배포 플랫폼이 부르는 담당자 운영 중지(INT-14, S15P31A406-240)를 실제 PostgreSQL·보안 설정으로 검증합니다. */
class InternalStopApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var ownerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        ownerId =
            insertReturningId(
                "INSERT INTO member (name, sso_subject, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'owner@example.com', 'DEVELOPER'::member_role) RETURNING member_id",
            )
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Test
    fun `운영 중인 앱의 중지를 담당자를 수행자로 시작하고 202로 알린다`() {
        val appId = insertApp("sales", "OPERATING")

        mockMvc
            .post("/internal/v1/apps/$appId/stop") { stopBody(ownerId, "더 이상 쓰지 않음") }
            .andExpect {
                status { isAccepted() }
                jsonPath("$.data.projectId") { value(appId) }
                jsonPath("$.data.operation") { value("STOP") }
                jsonPath("$.data.status") { value("IN_PROGRESS") }
                jsonPath("$.data.eventId") { exists() }
            }
        assertEquals(
            Triple("STOP_STARTED", ownerId, "더 이상 쓰지 않음"),
            jdbcTemplate.queryForObject(
                "SELECT event_type::text, actor_id, detail FROM lifecycle_event WHERE app_id = ?",
                { rs, _ -> Triple(rs.getString(1), rs.getLong(2), rs.getString(3)) },
                appId,
            ),
        )
    }

    @Test
    fun `운영 중이 아니거나 진행 중 작업이 있으면 409, 없는 앱은 404, 사유가 없으면 400이다`() {
        val developing = insertApp("dev-app", "DEVELOPING")
        val stopped = insertApp("stopped-app", "STOPPED")
        val running = insertApp("running-app", "OPERATING")
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOP_STARTED')", running)

        for (appId in listOf(developing, stopped, running)) {
            mockMvc
                .post("/internal/v1/apps/$appId/stop") { stopBody(ownerId, "사유") }
                .andExpect {
                    status { isConflict() }
                    jsonPath("$.error.code") { value("ERR-SVC-01") }
                }
        }
        mockMvc
            .post("/internal/v1/apps/999/stop") { stopBody(ownerId, "사유") }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-PROJ-01") }
            }
        mockMvc
            .post("/internal/v1/apps/$running/stop") { stopBody(ownerId, " ") }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
            }
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
    }

    @Test
    fun `배포 플랫폼 내부 호출 토큰이 아니면 401이다`() {
        val appId = insertApp("sales", "OPERATING")
        for (authorization in listOf(null, TestPlatformJwts.bearer(ownerId, setOf(PlatformRole.ADMIN)))) {
            mockMvc
                .post("/internal/v1/apps/$appId/stop") {
                    authorization?.let { header(HttpHeaders.AUTHORIZATION, it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"actorId":$ownerId,"reason":"사유"}"""
                }.andExpect { status { isUnauthorized() } }
        }
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
    }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.stopBody(
        actorId: Long,
        reason: String,
    ) {
        header(HttpHeaders.AUTHORIZATION, "Bearer ${TestOpsInternalTokens.registered}")
        contentType = MediaType.APPLICATION_JSON
        content = """{"actorId":$actorId,"reason":"$reason"}"""
    }

    private fun insertReturningId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun insertApp(
        domain: String,
        status: String,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                    "VALUES (?, 'FE_BE_DB'::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, 'img:dev', 'img:prod') RETURNING app_id",
                Long::class.java,
                "앱-$domain",
                ownerId,
                templateId,
                status,
                domain,
            ),
        )
}
