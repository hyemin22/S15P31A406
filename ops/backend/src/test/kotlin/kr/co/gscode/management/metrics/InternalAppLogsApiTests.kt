package kr.co.gscode.management.metrics

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.global.auth.TestMetricsTargetsTokens
import kr.co.gscode.management.global.auth.TestOpsInternalTokens
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 배포 플랫폼이 부르는 앱 로그(INT-06, ADR 0036)를 실제 PostgreSQL·보안 설정과 가짜 Loki([FakeLoki])로 검증합니다. */
class InternalAppLogsApiTests : OpsIntegrationTest() {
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
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'E-owner', 'owner@example.com', 'ADMIN'::member_role) RETURNING member_id",
            )
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        FakeLoki.reset()
    }

    @Test
    fun `그 환경 이미지의 로그를 중요도별 건수와 함께 나눠 담는다`() {
        val appId = insertApp("sales", dev = "registry/app@sha256:${"a".repeat(64)}")
        val now = Instant.now()
        FakeLoki.respondCounts = { 200 to FakeLoki.counts(mapOf("error" to 3, "warn" to 2, "info" to 40)) }
        val json =
            """{"@timestamp":"t","level":"ERROR","logger_name":"kr.example.SalesService","message":"매출 조회 실패",""" +
                """"stack_trace":"java.lang.IllegalStateException: boom\n\tat kr.example.SalesService.load(SalesService.kt:10)"}"""
        FakeLoki.respond = {
            200 to
                FakeLoki.stream(
                    mapOf("source" to "BE", "level" to "error"),
                    listOf(
                        now.minusSeconds(5) to json,
                        now.minusSeconds(10) to "APPLICATION FAILED TO START\nDescription:\nPort 8080 was already in use.",
                    ),
                )
        }

        mockMvc
            .get("/internal/v1/apps/$appId/logs?env=DEV&range=1h&level=WARN&limit=2") { header(HttpHeaders.AUTHORIZATION, bearer()) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.env") { value("DEV") }
                jsonPath("$.data.range") { value("1h") }
                jsonPath("$.data.level") { value("WARN") }
                jsonPath("$.data.imageName") { value("registry/app@sha256:${"a".repeat(64)}") }
                jsonPath("$.data.counts.ERROR") { value(3) }
                jsonPath("$.data.counts.WARN") { value(2) }
                jsonPath("$.data.counts.INFO") { value(40) }
                jsonPath("$.data.counts.DEBUG") { value(0) }
                jsonPath("$.data.lines.length()") { value(2) }
                jsonPath("$.data.lines[0].level") { value("ERROR") }
                jsonPath("$.data.lines[0].source") { value("BE") }
                jsonPath("$.data.lines[0].logger") { value("kr.example.SalesService") }
                jsonPath("$.data.lines[0].message") { value("매출 조회 실패") }
                jsonPath("$.data.lines[0].stackTrace") {
                    value("java.lang.IllegalStateException: boom\n\tat kr.example.SalesService.load(SalesService.kt:10)")
                }
                jsonPath("$.data.lines[1].logger") { value(nullValue()) }
                jsonPath("$.data.lines[1].message") { value("APPLICATION FAILED TO START") }
                jsonPath("$.data.lines[1].stackTrace") { value("Description:\nPort 8080 was already in use.") }
                jsonPath("$.data.truncated") { value(true) }
            }

        val digest = """| image_digest="sha256:${"a".repeat(64)}""""
        val logs = FakeLoki.requests.single()
        assertEquals("""{app_id="$appId",source=~"FE|BE",level=~"error|warn"} $digest""", logs.getValue("query"))
        assertEquals("2", logs.getValue("limit"))
        val counts = FakeLoki.countRequests.single()
        assertEquals(
            """sum by (level) (count_over_time({app_id="$appId",source=~"FE|BE"} $digest [60m]))""",
            counts.getValue("query"),
        )
    }

    @Test
    fun `ALL은 중요도로 거르지 않는다`() {
        val appId = insertApp("sales", prod = "sales:v1")

        mockMvc
            .get("/internal/v1/apps/$appId/logs?env=PROD&level=ALL") { header(HttpHeaders.AUTHORIZATION, bearer()) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.range") { value("24h") }
                jsonPath("$.data.lines.length()") { value(0) }
                jsonPath("$.data.truncated") { value(false) }
            }

        assertEquals("""{app_id="$appId",source=~"FE|BE"}""", FakeLoki.requests.single().getValue("query"))
        assertEquals("100", FakeLoki.requests.single().getValue("limit"))
    }

    @Test
    fun `배포 없는 환경·허용값 밖은 400, 없는 앱은 404, Loki 실패는 502다`() {
        val appId = insertApp("sales", dev = "sales:dev")
        val cases =
            mapOf(
                "/internal/v1/apps/$appId/logs?env=PROD" to 400,
                "/internal/v1/apps/$appId/logs?env=DEV&range=30d" to 400,
                "/internal/v1/apps/$appId/logs?env=DEV&limit=201" to 400,
                "/internal/v1/apps/$appId/logs?env=DEV&level=FATAL" to 400,
                "/internal/v1/apps/999/logs?env=DEV" to 404,
            )
        cases.forEach { (url, expected) ->
            val status =
                mockMvc
                    .get(url) { header(HttpHeaders.AUTHORIZATION, bearer()) }
                    .andReturn()
                    .response.status
            assertEquals(expected, status, url)
        }

        FakeLoki.respond = { 500 to "{}" }
        mockMvc
            .get("/internal/v1/apps/$appId/logs?env=DEV") { header(HttpHeaders.AUTHORIZATION, bearer()) }
            .andExpect {
                status { isBadGateway() }
                jsonPath("$.error.code") { value("ERR-COMMON-07") }
            }
    }

    @Test
    fun `배포 플랫폼 내부 호출 토큰이 아니면 401이고, 그 토큰으로 다른 운영 관리 API를 부를 수 없다`() {
        val appId = insertApp("sales", dev = "sales:dev")
        val authorizations =
            mapOf(
                "없음" to null,
                "등록 토큰과 다름" to "Bearer ${TestOpsInternalTokens.token()}",
                "지표 수집 토큰" to "Bearer ${TestMetricsTargetsTokens.registered}",
                "플랫폼 JWT" to TestPlatformJwts.bearer(ownerId, setOf(PlatformRole.ADMIN)),
            )
        authorizations.forEach { (case, authorization) ->
            val response =
                mockMvc
                    .get("/internal/v1/apps/$appId/logs?env=DEV") { authorization?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                    .andReturn()
                    .response
            assertEquals(401, response.status, case)
            assertTrue(response.contentAsString.contains("ERR-COMMON-02"), case)
        }
        assertTrue(FakeLoki.requests.isEmpty())

        mockMvc
            .get("/api/v1/admin/services/summary") { header(HttpHeaders.AUTHORIZATION, bearer()) }
            .andExpect { status { isUnauthorized() } }
    }

    private fun bearer() = "Bearer ${TestOpsInternalTokens.registered}"

    private fun insertReturningId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun insertApp(
        domain: String,
        dev: String? = null,
        prod: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                    "VALUES (?, 'FE_BE_DB'::app_type, 'DASHBOARD', ?, ?, 'DEVELOPING'::app_status, ?, ?, ?) RETURNING app_id",
                Long::class.java,
                "앱-$domain",
                ownerId,
                templateId,
                domain,
                dev,
                prod,
            ),
        )
}
