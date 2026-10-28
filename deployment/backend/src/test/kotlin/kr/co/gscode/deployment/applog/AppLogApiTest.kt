package kr.co.gscode.deployment.applog

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.RouteEnv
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
import kotlin.test.assertTrue

/** LOG-01 앱 로그 통합 테스트입니다. 운영 관리 내부 API는 [FakeAppLogClient]로 바꿉니다. */
@IntegrationTest
@Transactional
class AppLogApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val appLogs: FakeAppLogClient,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        appLogs.reset()
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId = insertApp("sales", "FE_BE_DB", dev = "apps/sales@sha256:abc")
    }

    @Test
    fun `담당 현업자는 확인용 로그를 중요도별 건수와 가리고 묶은 항목으로 본다`() {
        appLogs.counts = mapOf(AppLogLevel.ERROR to 3, AppLogLevel.INFO to 120)
        val at = OffsetDateTime.parse("2026-10-28T09:59:00+09:00")
        appLogs.lines =
            listOf(
                OpsAppLogLine(at, AppLogLevel.ERROR, "BE", "kr.example.Db", "연결 실패 password=abcd1234", "java.sql.SQLException: x"),
                OpsAppLogLine(
                    at.minusMinutes(1),
                    AppLogLevel.ERROR,
                    "BE",
                    "kr.example.Db",
                    "연결 실패 password=zzzz9999",
                    "java.sql.SQLException: x",
                ),
                OpsAppLogLine(at.minusMinutes(2), AppLogLevel.WARN, "FE", null, "TypeError: data is undefined", null),
            )

        logs(ownerId, "env=DEV&range=1h&level=WARN&limit=3").andExpect {
            status { isOk() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.projectName") { value("앱-sales") }
            jsonPath("$.data.appType") { value("FE_BE_DB") }
            jsonPath("$.data.env") { value("DEV") }
            jsonPath("$.data.imageName") { value(FakeAppLogClient.IMAGE) }
            jsonPath("$.data.range") { value("1h") }
            jsonPath("$.data.level") { value("WARN") }
            jsonPath("$.data.counts.ERROR") { value(3) }
            jsonPath("$.data.counts.WARN") { value(0) }
            jsonPath("$.data.counts.INFO") { value(120) }
            jsonPath("$.data.entries.length()") { value(2) }
            jsonPath("$.data.entries[0].message") { value("연결 실패 password=****") }
            jsonPath("$.data.entries[0].count") { value(2) }
            jsonPath("$.data.entries[0].stackTrace") { value("java.sql.SQLException: x") }
            jsonPath("$.data.entries[1].source") { value("FE") }
            jsonPath("$.data.scannedLines") { value(3) }
            jsonPath("$.data.truncated") { value(false) }
        }
        assertEquals(
            listOf(FakeAppLogClient.Request(projectId, RouteEnv.DEV, AppLogRange.HOUR, AppLogLevelFilter.WARN, 3)),
            appLogs.requests,
        )
    }

    @Test
    fun `관리자는 남의 앱도 보고, 다른 현업자는 403이다`() {
        jdbcTemplate.update("UPDATE app SET deploy_image_name = 'apps/sales@sha256:abc' WHERE app_id = ?", projectId)

        logs(adminId, "env=PROD").andExpect { status { isOk() } }
        logs(otherId, "env=PROD").andExpect { error(403, ErrorCode.FORBIDDEN.code) }

        assertEquals(
            listOf(FakeAppLogClient.Request(projectId, RouteEnv.PROD, AppLogRange.DAY, AppLogLevelFilter.ERROR, 100)),
            appLogs.requests,
        )
    }

    @Test
    fun `정적 앱·배포 없는 환경·없는 앱·잘못된 값은 운영 관리에 묻지 않고 거절한다`() {
        val staticApp = insertApp("static", "STATIC_WEBSITE", dev = "static/files")

        get(ownerId, "/api/v1/projects/$staticApp/logs?env=DEV").andExpect { error(409, "ERR-LOG-01") }
        logs(ownerId, "env=PROD").andExpect { error(409, "ERR-LOG-02") }
        get(ownerId, "/api/v1/projects/999999/logs?env=DEV").andExpect { error(404, "ERR-PROJ-01") }
        logs(ownerId, "env=DEV&range=30d").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("range") }
        }
        logs(ownerId, "env=DEV&limit=0").andExpect { error(400, "ERR-COMMON-01") }
        logs(ownerId, "env=DEV&limit=201").andExpect { error(400, "ERR-COMMON-01") }
        logs(ownerId, "env=STAGE").andExpect { error(400, "ERR-COMMON-01") }
        logs(ownerId, "level=ERROR").andExpect { error(400, "ERR-COMMON-01") }

        assertTrue(appLogs.requests.isEmpty())
    }

    @Test
    fun `로그 저장소가 준비되지 않았으면 ERR-LOG-03이다`() {
        appLogs.failure = ErrorCode.LOG_STORE_NOT_READY

        logs(ownerId, "env=DEV").andExpect { error(503, "ERR-LOG-03") }
    }

    private fun logs(
        memberId: Long,
        query: String,
    ): ResultActionsDsl = get(memberId, "/api/v1/projects/$projectId/logs?$query")

    private fun get(
        memberId: Long,
        url: String,
    ): ResultActionsDsl = mockMvc.get(url) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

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
            INSERT INTO member (name, sso_subject, employee_no, email, role)
            VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun insertApp(
        domain: String,
        type: String,
        dev: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
            VALUES ('앱-$domain', '$type', 'DASHBOARD', $ownerId, $templateId, '$domain', '$dev') RETURNING app_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
