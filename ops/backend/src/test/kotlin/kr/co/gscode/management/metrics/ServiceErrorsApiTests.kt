package kr.co.gscode.management.metrics

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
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

/** 오류(OPS-04, 기능 명세서 9.1.7)를 실제 PostgreSQL과 가짜 Prometheus([FakePrometheus])·Loki([FakeLoki])로 검증합니다. */
class ServiceErrorsApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var otherDeveloperId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        ownerId = insertMember("DEVELOPER", "owner")
        otherDeveloperId = insertMember("DEVELOPER", "other")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        FakePrometheus.reset()
        FakeLoki.reset()
    }

    @Test
    fun `점 간격마다의 5xx 건수와 합계, FE·BE 최근 오류 로그를 최신순으로 준다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { params ->
            // 질의는 첫 점보다 한 점 앞에서 시작합니다. 카운터가 10 → 13 → 43이면 첫 점 3건, 둘째 점 30건
            val baseline = params.getValue("start").toLong()
            val step = params.getValue("step").toLong()
            200 to FakePrometheus.matrix(listOf(baseline to "10", baseline + step to "13", baseline + 2 * step to "43"))
        }
        val now = Instant.now()
        FakeLoki.respond = {
            200 to
                FakeLoki.streams(
                    mapOf(
                        "BE" to listOf(now.minusSeconds(10) to "GET /api/v1/sales upstream timeout"),
                        "FE" to listOf(now.minusSeconds(5) to "TypeError: data is undefined"),
                    ),
                )
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.env") { value("PROD") }
                jsonPath("$.data.range") { value("1h") }
                jsonPath("$.data.total5xx") { value(33) }
                jsonPath("$.data.points.length()") { value(60) }
                jsonPath("$.data.points[0].count") { value(3) }
                jsonPath("$.data.points[1].count") { value(30) }
                jsonPath("$.data.points[2].count") { value(0) }
                jsonPath("$.data.recentErrors.length()") { value(2) }
                jsonPath("$.data.recentErrors[0].source") { value("FE") }
                jsonPath("$.data.recentErrors[0].message") { value("TypeError: data is undefined") }
                jsonPath("$.data.recentErrors[1].source") { value("BE") }
                jsonPath("$.data.warnings.length()") { value(0) }
            }
    }

    @Test
    fun `5xx는 앱과 환경 라벨로 고르고 actuator 요청을 빼며 로그는 오류 로그 최신 50건을 묻는다`() {
        val appId = insertApp("sales", prod = true)

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.range") { value("24h") }
                jsonPath("$.data.total5xx") { value(0) }
                jsonPath("$.data.points.length()") { value(288) }
            }

        val prometheus = FakePrometheus.requests.single()
        assertEquals(
            """http_server_requests_seconds_count{app_id="$appId",env="PROD",status=~"5..",uri!~"/actuator.*"}""",
            prometheus["query"],
        )
        assertEquals("300", prometheus["step"])
        // 첫 점은 시작 시각 5분 뒤이고, 그 증가분을 세려고 시작 시각부터 묻습니다. 합계는 기간(24시간)만큼입니다.
        assertEquals(86_400, prometheus.getValue("end").toLong() - prometheus.getValue("start").toLong())
        val loki = FakeLoki.requests.single()
        assertEquals("""{app_id="$appId",level="error",source=~"FE|BE"} | image_digest="$PROD_DIGEST"""", loki["query"])
        assertEquals("50", loki["limit"])
        assertEquals("backward", loki["direction"])
    }

    @Test
    fun `오류 로그는 조회한 순간까지 묻고 5xx 점만 점 간격에 맞춘 시각까지 묻는다`() {
        val appId = insertApp("sales", prod = true)
        val before = Instant.now().epochSecond

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=24h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect { status { isOk() } }

        val after = Instant.now().epochSecond
        assertEquals(
            0,
            FakePrometheus.requests
                .single()
                .getValue("end")
                .toLong() % 300,
        )
        // Loki의 start·end는 나노초라 마지막 9자리를 떼면 초입니다.
        val loki = FakeLoki.requests.single()
        val logsEnd = loki.getValue("end").dropLast(9).toLong()
        assertTrue(logsEnd in before..after, "logsEnd=$logsEnd before=$before after=$after")
        assertEquals(logsEnd - 24 * 3600, loki.getValue("start").dropLast(9).toLong())
    }

    @Test
    fun `재시작 뒤 처음 생긴 카운터는 그 값을 세고 값이 줄면 재시작으로 보고 새 값을 센다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { params ->
            val baseline = params.getValue("start").toLong()
            val step = params.getValue("step").toLong()
            val (first, second, third) = listOf(baseline + step, baseline + 2 * step, baseline + 3 * step)
            200 to
                FakePrometheus.podMatrix(
                    mapOf(
                        // 예전 pod: 둘째 점에 2건 늘고 사라짐
                        "old-500" to listOf(baseline to "5", first to "5", second to "7"),
                        // 새 pod에서 처음 난 503: 카운터가 1로 처음 생김
                        "new-503" to listOf(third to "1"),
                        // 재시작으로 4 → 1로 줄었다가 3이 됨: 1건, 2건
                        "restarted-504" to listOf(baseline to "4", second to "1", third to "3"),
                        // 첫 점 앞에만 있는 카운터는 세지 않음
                        "gone-502" to listOf(baseline to "9"),
                    ),
                )
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.points[0].count") { value(0) }
                jsonPath("$.data.points[1].count") { value(3) }
                jsonPath("$.data.points[2].count") { value(3) }
                jsonPath("$.data.total5xx") { value(6) }
            }
    }

    @Test
    fun `1시간 범위에서도 5xx 한 건은 한 점에만 센다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { params ->
            val baseline = params.getValue("start").toLong()
            val step = params.getValue("step").toLong()
            // 열째 점과 열한째 점 사이에 5xx 한 건. 그 뒤로 수집은 같은 값으로 계속 들어옴
            200 to FakePrometheus.matrix((0..20).map { baseline + it * step to if (it < 11) "1" else "2" })
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.points[9].count") { value(0) }
                jsonPath("$.data.points[10].count") { value(1) }
                jsonPath("$.data.points[11].count") { value(0) }
                jsonPath("$.data.total5xx") { value(1) }
            }
    }

    @Test
    fun `5xx를 상태 코드별로 나눠 점마다와 기간 합계로 준다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { params ->
            val baseline = params.getValue("start").toLong()
            val step = params.getValue("step").toLong()
            200 to
                FakePrometheus.statusMatrix(
                    mapOf(
                        // 첫 점에 500 1건
                        ("500" to "/api/v1/orders") to listOf(baseline to "4", baseline + step to "5", baseline + 2 * step to "5"),
                        // 둘째 점에 503 2건(주소 두 곳에서 1건씩, 한 곳은 카운터가 처음 생김)
                        ("503" to "/api/v1/prices") to listOf(baseline to "0", baseline + 2 * step to "1"),
                        ("503" to "/api/v1/areas") to listOf(baseline + 2 * step to "1"),
                    ),
                )
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.points[0].count") { value(1) }
                jsonPath("$.data.points[0].byStatus['500']") { value(1) }
                jsonPath("$.data.points[1].count") { value(2) }
                jsonPath("$.data.points[1].byStatus['503']") { value(2) }
                jsonPath("$.data.points[1].byStatus['500']") { doesNotExist() }
                jsonPath("$.data.points[2].byStatus") { isEmpty() }
                jsonPath("$.data.total5xx") { value(3) }
                jsonPath("$.data.total5xxByStatus['500']") { value(1) }
                jsonPath("$.data.total5xxByStatus['503']") { value(2) }
            }
    }

    @Test
    fun `오류 로그 건수는 최근 오류 로그와 같은 조건으로 5xx 점과 같은 시각마다 센다`() {
        val appId = insertApp("sales", prod = true)
        FakeLoki.respondRangeCounts = { params ->
            // 지표 질의는 첫 점부터 점 간격마다 계산합니다. 첫 점 2건, 셋째 점 1건
            val first = params.getValue("start").dropLast(9).toLong()
            val step = params.getValue("step").toLong()
            200 to FakeLoki.rangeCounts(mapOf(first to 2L, first + 2 * step to 1L))
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD&range=1h") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.totalErrorLogs") { value(3) }
                jsonPath("$.data.errorLogPoints.length()") { value(60) }
                jsonPath("$.data.errorLogPoints[0].count") { value(2) }
                jsonPath("$.data.errorLogPoints[1].count") { value(0) }
                jsonPath("$.data.errorLogPoints[2].count") { value(1) }
                jsonPath("$.data.warnings.length()") { value(0) }
            }

        val counts = FakeLoki.rangeCountRequests.single()
        assertEquals(
            """sum(count_over_time({app_id="$appId",level="error",source=~"FE|BE"} | image_digest="$PROD_DIGEST" [60s]))""",
            counts["query"],
        )
        assertEquals("60", counts["step"])
        // 첫 점은 5xx 질의 시작(첫 점보다 한 점 앞)의 한 점 뒤이고, 마지막 점은 5xx와 같습니다. Loki 시각은 나노초입니다.
        val prometheus = FakePrometheus.requests.single()
        assertEquals(prometheus.getValue("start").toLong() + 60, counts.getValue("start").dropLast(9).toLong())
        assertEquals(prometheus.getValue("end"), counts.getValue("end").dropLast(9))
    }

    @Test
    fun `오류 로그는 환경에 배포된 이미지의 digest로 거르고 digest가 없으면 앱 전체를 묻는다`() {
        val appId = insertApp("sales", dev = true, prod = true)
        val tagOnly = insertApp("legacy", dev = true, digest = false)

        listOf("$appId/errors?env=DEV", "$appId/errors?env=PROD", "$tagOnly/errors?env=DEV").forEach {
            mockMvc
                .get("/api/v1/services/$it") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect { status { isOk() } }
        }

        assertEquals(
            listOf(
                """{app_id="$appId",level="error",source=~"FE|BE"} | image_digest="$DEV_DIGEST"""",
                """{app_id="$appId",level="error",source=~"FE|BE"} | image_digest="$PROD_DIGEST"""",
                """{app_id="$tagOnly",level="error",source=~"FE|BE"}""",
            ),
            FakeLoki.requests.map { it["query"] },
        )
    }

    @Test
    fun `logstash JSON 줄은 메시지와 예외 첫 줄만 주고 그 밖의 줄은 원문 그대로 준다`() {
        val appId = insertApp("sales", prod = true)
        val withException =
            """{"@timestamp":"2026-10-28T09:15:06.217+09:00","@version":"1","message":"주문 조회 실패: orderId=42",""" +
                """"logger_name":"kr.co.gscode.app.order.OrderService","level":"ERROR","level_value":40000,""" +
                """"stack_trace":"java.lang.IllegalStateException: 재고 서비스 응답 없음\n\tat app.OrderService.find(OrderService.kt:31)\n"}"""
        val fromFrontend = """{"message":"프론트 오류: Cannot read properties of undefined (화면: /orders)","level":"ERROR","source":"FE"}"""
        val text = "2026-10-28T09:15:06.217+09:00 ERROR 1 --- [sales] [nio-8080-exec-1] k.c.g.app.order.OrderService : DB 연결 실패"
        val noMessage = """{"level":"ERROR","msg":"다른 형식"}"""
        val broken = "{not json"
        val now = Instant.now()
        FakeLoki.respond = {
            200 to
                FakeLoki.streams(
                    mapOf(
                        "BE" to
                            listOf(
                                now.minusSeconds(1) to withException,
                                now.minusSeconds(3) to text,
                                now.minusSeconds(4) to noMessage,
                                now.minusSeconds(5) to broken,
                            ),
                        "FE" to listOf(now.minusSeconds(2) to fromFrontend),
                    ),
                )
        }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.recentErrors[0].message") {
                    value("주문 조회 실패: orderId=42 — java.lang.IllegalStateException: 재고 서비스 응답 없음")
                }
                jsonPath("$.data.recentErrors[1].source") { value("FE") }
                jsonPath("$.data.recentErrors[1].message") { value("프론트 오류: Cannot read properties of undefined (화면: /orders)") }
                jsonPath("$.data.recentErrors[2].message") { value(text) }
                jsonPath("$.data.recentErrors[3].message") { value(noMessage) }
                jsonPath("$.data.recentErrors[4].message") { value(broken) }
            }
    }

    @Test
    fun `5xx 건수만 실패하면 건수를 비우고 COUNTS 안내를 준다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { 500 to """{"status":"error","error":"boom"}""" }
        FakeLoki.respond = { 200 to FakeLoki.streams(mapOf("BE" to listOf(Instant.now() to "boom"))) }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.total5xx") { value(nullValue()) }
                jsonPath("$.data.points.length()") { value(0) }
                jsonPath("$.data.recentErrors.length()") { value(1) }
                jsonPath("$.data.warnings.length()") { value(1) }
                jsonPath("$.data.warnings[0].source") { value("COUNTS") }
            }
    }

    @Test
    fun `오류 로그만 실패하면 로그를 비우고 LOGS 안내를 준다`() {
        val appId = insertApp("sales", prod = true)
        FakeLoki.respond = { 500 to "" }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.total5xx") { value(0) }
                jsonPath("$.data.recentErrors.length()") { value(0) }
                jsonPath("$.data.warnings.length()") { value(1) }
                jsonPath("$.data.warnings[0].source") { value("LOGS") }
            }
    }

    @Test
    fun `오류 로그 건수만 실패하면 건수를 비우고 LOG_COUNTS 안내를 준다`() {
        val appId = insertApp("sales", prod = true)
        FakeLoki.respondRangeCounts = { 500 to "" }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.total5xx") { value(0) }
                jsonPath("$.data.totalErrorLogs") { value(nullValue()) }
                jsonPath("$.data.errorLogPoints.length()") { value(0) }
                jsonPath("$.data.warnings.length()") { value(1) }
                jsonPath("$.data.warnings[0].source") { value("LOG_COUNTS") }
            }
    }

    @Test
    fun `5xx 건수·오류 로그 건수·오류 로그가 모두 실패하면 502다`() {
        val appId = insertApp("sales", prod = true)
        FakePrometheus.respond = { 500 to "" }
        FakeLoki.respond = { 500 to "" }
        FakeLoki.respondRangeCounts = { 500 to "" }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isBadGateway() }
                jsonPath("$.error.code") { value("ERR-COMMON-07") }
            }
    }

    @Test
    fun `정적 앱은 5xx 건수 없이 로그만 주고 로그 목록·건수가 모두 실패하면 502다`() {
        val appId = insertApp("static", type = "STATIC_WEBSITE", prod = true)
        FakeLoki.respond = { 200 to FakeLoki.streams(mapOf("FE" to listOf(Instant.now() to "ChunkLoadError"))) }

        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.total5xx") { value(nullValue()) }
                jsonPath("$.data.points.length()") { value(0) }
                jsonPath("$.data.recentErrors[0].source") { value("FE") }
                jsonPath("$.data.warnings.length()") { value(0) }
            }
        assertTrue(FakePrometheus.requests.isEmpty())

        FakeLoki.respond = { 500 to "" }
        FakeLoki.respondRangeCounts = { 500 to "" }
        mockMvc
            .get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
            .andExpect { status { isBadGateway() } }
    }

    @Test
    fun `관리자·승인자·그 앱의 담당자만 조회하고 다른 현업자는 403이다`() {
        val appId = insertApp("sales", prod = true)

        fun request(
            memberId: Long,
            role: PlatformRole,
        ) = mockMvc.get("/api/v1/services/$appId/errors?env=PROD") { header(HttpHeaders.AUTHORIZATION, bearer(memberId, role)) }

        request(reviewerId, PlatformRole.REVIEWER).andExpect { status { isOk() } }
        request(ownerId, PlatformRole.DEVELOPER).andExpect { status { isOk() } }
        request(otherDeveloperId, PlatformRole.DEVELOPER).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
    }

    @Test
    fun `배포 없는 환경·허용값 밖은 400이고 없는 앱은 404다`() {
        val prodOnly = insertApp("sales", prod = true)

        fun request(query: String) = mockMvc.get("/api/v1/services/$query") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }

        request("$prodOnly/errors?env=DEV").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("env") }
        }
        request("$prodOnly/errors?env=PROD&range=2h").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("range") }
        }
        request("$prodOnly/errors").andExpect { status { isBadRequest() } }
        request("99999/errors?env=PROD").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PROJ-01") }
        }
        assertTrue(FakePrometheus.requests.isEmpty())
        assertTrue(FakeLoki.requests.isEmpty())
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
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        domain: String,
        type: String = "FE_BE_DB",
        dev: Boolean = false,
        prod: Boolean = false,
        digest: Boolean = true,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'OPERATING'::app_status, ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            type,
            ownerId,
            templateId,
            domain,
            if (dev) (if (digest) "registry.example/apps/$domain@$DEV_DIGEST" else "$domain:dev") else null,
            if (prod) (if (digest) "registry.example/apps/$domain@$PROD_DIGEST" else "$domain:v1") else null,
        )

    private companion object {
        val DEV_DIGEST = "sha256:" + "d".repeat(64)
        val PROD_DIGEST = "sha256:" + "a".repeat(64)
    }
}
