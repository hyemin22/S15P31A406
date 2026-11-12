package kr.co.gscode.management.global.web

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URI
import kotlin.test.assertEquals

/** 요청 글자 검사(S15P31A406-577, P-02): NUL·잘못된 UTF-8은 DB에 닿아 500이 되기 전에 400으로 거절합니다. */
class RequestTextFilterTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var adminId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO member (name, sso_subject, email, role) VALUES ('관리자', 'sso-admin', 'admin@example.com', 'ADMIN'::member_role) RETURNING member_id",
                    Long::class.java,
                ),
            )
    }

    @Test
    fun `회원 검색과 서비스 목록의 검색어에 NUL이나 잘못된 UTF-8이 있으면 400과 파라미터 이름으로 알린다`() {
        listOf("/api/v1/admin/members", "/api/v1/admin/services").forEach { path ->
            listOf("a%00b", "a%C3%28b", "%FF").forEach { keyword ->
                mockMvc.get(URI.create("$path?keyword=$keyword")) { header(HttpHeaders.AUTHORIZATION, bearer()) }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                    jsonPath("$.error.fields[0].field") { value("keyword") }
                }
            }
        }
        mockMvc
            .get(
                URI.create("/api/v1/admin/members?keyword=%EA%B4%80%EB%A6%AC"),
            ) { header(HttpHeaders.AUTHORIZATION, bearer()) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data[0].name") { value("관리자") }
            }
    }

    @Test
    fun `JSON 본문의 NUL은 400으로 거절하고 알림을 남기지 않는다`() {
        mockMvc
            .post("/api/v1/admin/notifications") {
                header(HttpHeaders.AUTHORIZATION, bearer())
                contentType = MediaType.APPLICATION_JSON
                content = """{"target":"ALL","channels":["PLATFORM"],"title":"점검\u0000","content":"내용"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("body") }
            }
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Int::class.java))
    }

    @Test
    fun `로그인하지 않은 요청은 글자 검사보다 먼저 401을 받는다`() {
        mockMvc.get(URI.create("/api/v1/admin/members?keyword=a%00b")).andExpect { status { isUnauthorized() } }
    }

    private fun bearer() = TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN))
}
