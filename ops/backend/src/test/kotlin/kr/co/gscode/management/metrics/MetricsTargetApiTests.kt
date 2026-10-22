package kr.co.gscode.management.metrics

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.auth.TestMetricsTargetsTokens
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals

/** 지표 수집 대상 목록(S15P31A406-178)을 실제 PostgreSQL과 보안 설정으로 검증합니다. */
class MetricsTargetApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var adminId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Test
    fun `헬스체크 대상 규칙대로 호스트와 라벨을 http_sd 형식으로 준다`() {
        val both = insertApp("both", AppStatus.OPERATING, dev = true, prod = true)
        val devOnly = insertApp("devonly", AppStatus.DEVELOPING, dev = true)
        insertApp("static", AppStatus.OPERATING, type = "STATIC_WEBSITE", dev = true, prod = true)
        insertApp("nodeploy", AppStatus.DEVELOPING)
        insertEvent(insertApp("stopping", AppStatus.OPERATING, prod = true), "STOP_STARTED")
        val restarting = insertApp("restarting", AppStatus.STOPPED, prod = true)
        insertEvent(restarting, "RESTART_STARTED")
        val restoring = insertApp("restoring", AppStatus.ARCHIVED, prod = true)
        insertEvent(restoring, "RESTORE_STARTED")

        val body =
            mockMvc
                .get("/internal/v1/metrics/targets") { header(HttpHeaders.AUTHORIZATION, "Bearer ${TestMetricsTargetsTokens.registered}") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString

        val expected =
            listOf(
                group(both, "both", "both.dev.gscode.co.kr", "DEV"),
                group(both, "both", "both.gscode.co.kr", "PROD"),
                group(devOnly, "devonly", "devonly.dev.gscode.co.kr", "DEV"),
                group(restarting, "restarting", "restarting.gscode.co.kr", "PROD"),
                group(restoring, "restoring", "restoring.gscode.co.kr", "PROD"),
            ).joinToString(",", "[", "]")
        assertEquals(expected, body)
    }

    @Test
    fun `토큰이 없거나 등록 토큰과 다르거나 플랫폼 JWT면 401이다`() {
        insertApp("sales", AppStatus.OPERATING, prod = true)
        val authorizations =
            mapOf(
                "없음" to null,
                "등록 토큰과 다름" to "Bearer ${TestMetricsTargetsTokens.token()}",
                "플랫폼 JWT" to TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)),
            )

        authorizations.forEach { (case, authorization) ->
            val status =
                mockMvc
                    .get("/internal/v1/metrics/targets") { authorization?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                    .andReturn()
                    .response.status
            assertEquals(401, status, case)
        }
    }

    @Test
    fun `지표 수집 토큰으로는 다른 운영 관리 API를 부를 수 없다`() {
        mockMvc
            .get("/api/v1/admin/services/summary") { header(HttpHeaders.AUTHORIZATION, "Bearer ${TestMetricsTargetsTokens.registered}") }
            .andExpect { status { isUnauthorized() } }
    }

    private fun group(
        appId: Long,
        domain: String,
        host: String,
        env: String,
    ) = """{"targets":["$host"],"labels":{"app_id":"$appId","app":"$domain","env":"$env"}}"""

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) VALUES (?, ?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "E-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        domain: String,
        status: AppStatus,
        type: String = "FE_BE_DB",
        dev: Boolean = false,
        prod: Boolean = false,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            type,
            adminId,
            templateId,
            status.name,
            domain,
            if (dev) "$domain:dev" else null,
            if (prod) "$domain:v1" else null,
        )

    private fun insertEvent(
        appId: Long,
        type: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, ?::lifecycle_event_type, ?)",
            appId,
            type,
            adminId,
        )
    }
}
