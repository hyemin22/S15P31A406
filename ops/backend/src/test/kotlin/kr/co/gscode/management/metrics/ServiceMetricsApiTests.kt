package kr.co.gscode.management.metrics

import com.jayway.jsonpath.JsonPath
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.FakeDeploymentPlatform
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 성능 지표(OPS-03, 기능 명세서 9.1.6)를 실제 PostgreSQL과 가짜 Prometheus([FakePrometheus])·가짜 배포 플랫폼([FakeDeploymentPlatform])으로 검증합니다. */
class ServiceMetricsApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var adminId = 0L
    private var reviewerId = 0L
    private var developerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        developerId = insertMember("DEVELOPER", "developer")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        FakePrometheus.reset()
        FakeDeploymentPlatform.reset()
    }

    @Test
    fun `pod 하나의 상한을 배포 플랫폼에서 받고 실패하면 상한만 null이다`() {
        val appId = insertApp("sales", prod = true)
        FakeDeploymentPlatform.respond =
            { 200 to FakeDeploymentPlatform.deployInfo(FakeDeploymentPlatform.project(appId, limits = 500 to 512)) }

        mockMvc
            .get("/api/v1/services/$appId/metrics?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.limits.cpuMillicores") { value(500) }
                jsonPath("$.data.limits.memoryMiB") { value(512) }
            }
        assertEquals("$appId", FakeDeploymentPlatform.requests.single().projectIds)

        FakeDeploymentPlatform.respond = { 500 to """{"error":{"code":"ERR-COMMON-99"}}""" }
        mockMvc
            .get("/api/v1/services/$appId/metrics?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.limits") { value(nullValue()) }
            }
    }

    @Test
    fun `pod별 값과 앱 합계를 같은 시각의 점으로 주고 데이터 없는 구간과 요청 없는 평균 응답 시간은 null이다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { params ->
            val start = params.getValue("start").toLong()
            val step = params.getValue("step").toLong()
            val query = params.getValue("query")
            val series =
                when {
                    "http_server_requests_seconds_sum" in query ->
                        mapOf("pod-a" to listOf(start to "0.05", start + 2 * step to "0"), "pod-b" to listOf(start to "0.04"))
                    "http_server_requests_seconds_count" in query ->
                        mapOf("pod-a" to listOf(start to "1.0", start + 2 * step to "0"), "pod-b" to listOf(start to "0.5"))
                    "process_cpu_usage" in query -> mapOf("pod-a" to listOf(start to "0.2"), "pod-b" to listOf(start to "0.1"))
                    else -> mapOf("pod-a" to listOf(start to "314572800"), "pod-b" to listOf(start to "209715200"))
                }
            200 to FakePrometheus.podMatrix(series)
        }

        val body =
            mockMvc
                .get("/api/v1/services/$appId/metrics?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.env") { value("PROD") }
                    jsonPath("$.data.range") { value("1h") }
                    jsonPath("$.data.limits") { value(nullValue()) }
                    // 앱 합계: 평균 응답 시간은 전체 요청 기준 (0.05 + 0.04) / (1.0 + 0.5)
                    jsonPath("$.data.points.length()") { value(61) }
                    jsonPath("$.data.points[0].requestsPerSecond") { value(1.5) }
                    jsonPath("$.data.points[0].avgResponseMs") { value(60.0) }
                    jsonPath("$.data.points[0].cpuMillicores") { value(300) }
                    jsonPath("$.data.points[0].memoryMiB") { value(500) }
                    jsonPath("$.data.points[1].requestsPerSecond") { value(nullValue()) }
                    jsonPath("$.data.points[1].memoryMiB") { value(nullValue()) }
                    jsonPath("$.data.points[2].requestsPerSecond") { value(0.0) }
                    jsonPath("$.data.points[2].avgResponseMs") { value(nullValue()) }
                    // pod별
                    jsonPath("$.data.pods.length()") { value(2) }
                    jsonPath("$.data.pods[0].pod") { value("pod-a") }
                    jsonPath("$.data.pods[0].points.length()") { value(61) }
                    jsonPath("$.data.pods[0].points[0].requestsPerSecond") { value(1.0) }
                    jsonPath("$.data.pods[0].points[0].avgResponseMs") { value(50.0) }
                    jsonPath("$.data.pods[0].points[0].cpuMillicores") { value(200) }
                    jsonPath("$.data.pods[0].points[0].memoryMiB") { value(300) }
                    jsonPath("$.data.pods[1].pod") { value("pod-b") }
                    jsonPath("$.data.pods[1].points[0].avgResponseMs") { value(80.0) }
                    jsonPath("$.data.pods[1].points[0].memoryMiB") { value(200) }
                    jsonPath("$.data.pods[1].points[2].requestsPerSecond") { value(nullValue()) }
                }.andReturn()
                .response.contentAsString

        val start =
            FakePrometheus.requests
                .first()
                .getValue("start")
                .toLong()
        val expectedFirst = OffsetDateTime.ofInstant(Instant.ofEpochSecond(start), ZoneId.of("Asia/Seoul"))
        assertEquals(
            expectedFirst,
            OffsetDateTime.parse(JsonPath.read<String>(body, "$.data.points[0].at"), DateTimeFormatter.ISO_OFFSET_DATE_TIME),
        )
    }

    @Test
    fun `질의는 앱과 환경 라벨로 고르고 pod별로 나눈다`() {
        val appId = insertApp("sales", prod = true)

        mockMvc
            .get("/api/v1/services/$appId/metrics?env=PROD&range=24h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.points.length()") { value(289) }
                jsonPath("$.data.pods.length()") { value(0) }
            }

        assertEquals(4, FakePrometheus.requests.size)
        FakePrometheus.requests.forEach { params ->
            val query = params.getValue("query")
            assertTrue(query.startsWith("sum by (pod) ("), query)
            assertTrue("app_id=\"$appId\",env=\"PROD\"" in query, query)
            assertEquals("300", params["step"])
            assertEquals(86_400, params.getValue("end").toLong() - params.getValue("start").toLong())
        }
        // TPS·평균 응답 시간은 /actuator 요청(헬스체크·지표 수집)을 뺍니다.
        assertEquals(2, FakePrometheus.requests.count { "uri!~\"/actuator.*\"" in it.getValue("query") })
    }

    @Test
    fun `점은 조회한 순간까지 찍고 네 질의가 같은 시작·끝을 쓴다`() {
        val appId = insertApp("sales", prod = true)
        val before = Instant.now().epochSecond

        mockMvc
            .get("/api/v1/services/$appId/metrics?env=PROD&range=24h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect { status { isOk() } }

        val after = Instant.now().epochSecond
        val ranges = FakePrometheus.requests.map { it.getValue("start").toLong() to it.getValue("end").toLong() }.toSet()
        assertEquals(1, ranges.size, ranges.toString())
        val end = ranges.single().second
        // 끝 시각을 점 간격(5분)에 맞춰 내리지 않으므로 요청한 순간이 끝입니다.
        assertTrue(end in before..after, "end=$end before=$before after=$after")
    }

    @Test
    fun `Prometheus가 실패하거나 오류로 답하면 502다`() {
        val appId = insertApp("sales", prod = true)

        listOf(500 to """{"status":"error","error":"boom"}""", 200 to """{"status":"error","error":"bad query"}""").forEach { response ->
            FakePrometheus.respond = { response }
            mockMvc
                .get("/api/v1/services/$appId/metrics?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isBadGateway() }
                    jsonPath("$.error.code") { value("ERR-COMMON-07") }
                }
        }
    }

    @Test
    fun `정적 앱·배포 없는 환경·허용값 밖은 400이고 없는 앱은 404다`() {
        val staticApp = insertApp("static", type = "STATIC_WEBSITE", dev = true, prod = true)
        val prodOnly = insertApp("sales", prod = true)

        fun request(query: String) = mockMvc.get("/api/v1/services/$query") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }

        request("$staticApp/metrics?env=PROD").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
        }
        request("$prodOnly/metrics?env=DEV").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("env") }
        }
        request("$prodOnly/metrics?env=PROD&range=2h").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("range") }
        }
        request("$prodOnly/metrics?env=STAGE").andExpect { status { isBadRequest() } }
        request("$prodOnly/metrics").andExpect { status { isBadRequest() } }
        request("99999/metrics?env=PROD").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PROJ-01") }
        }
        assertTrue(FakePrometheus.requests.isEmpty())
    }

    @Test
    fun `관리자와 승인자만 조회하고 담당자는 403이다`() {
        val appId = insertApp("sales", prod = true)

        mockMvc
            .get(
                "/api/v1/services/$appId/metrics?env=PROD",
            ) { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId, PlatformRole.REVIEWER)) }
            .andExpect { status { isOk() } }
        mockMvc
            .get(
                "/api/v1/services/$appId/metrics?env=PROD",
            ) { header(HttpHeaders.AUTHORIZATION, bearer(developerId, PlatformRole.DEVELOPER)) }
            .andExpect { status { isForbidden() } }
    }

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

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
        type: String = "FE_BE_DB",
        dev: Boolean = false,
        prod: Boolean = false,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'OPERATING'::app_status, ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            type,
            developerId,
            templateId,
            domain,
            if (dev) "$domain:dev" else null,
            if (prod) "$domain:v1" else null,
        )
}
