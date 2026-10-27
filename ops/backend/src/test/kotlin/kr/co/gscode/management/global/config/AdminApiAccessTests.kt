package kr.co.gscode.management.global.config

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/** 운영 관리 API(`/api/v1/admin` 아래)는 토큰의 역할이 관리자여야 합니다(S15P31A406-262). 현업자 API는 그대로 둡니다. */
class AdminApiAccessTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var memberId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        // DB 역할은 관리자로 두어, 토큰의 역할만으로 막히는지 확인합니다.
        memberId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO member (name, sso_subject, employee_no, email, role, status) " +
                        "VALUES ('관리자', 'sso-A-0001', 'A-0001', 'a@example.com', 'ADMIN'::member_role, 'ACTIVE'::member_status) " +
                        "RETURNING member_id",
                    Long::class.java,
                ),
            )
    }

    @Test
    fun `관리자 토큰은 운영 관리 API를 부를 수 있다`() {
        searchMembers(PlatformRole.ADMIN).andExpect { status { isOk() } }
    }

    @Test
    fun `현업자·승인자 토큰은 운영 관리 API에서 403이다`() {
        listOf(PlatformRole.DEVELOPER, PlatformRole.REVIEWER).forEach { role ->
            searchMembers(role).andExpect {
                status { isForbidden() }
                jsonPath("$.error.code") { value("ERR-COMMON-03") }
            }
        }
    }

    @Test
    fun `토큰이 없으면 운영 관리 API에서 401이다`() {
        mockMvc.get("/api/v1/admin/members") { param("keyword", "관리") }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("ERR-COMMON-02") }
        }
    }

    @Test
    fun `현업자 토큰도 내 알림은 그대로 부를 수 있다`() {
        mockMvc
            .get("/api/v1/notifications") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(PlatformRole.DEVELOPER)))
            }.andExpect { status { isOk() } }
    }

    private fun searchMembers(role: PlatformRole) =
        mockMvc.get("/api/v1/admin/members") {
            param("keyword", "관리")
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(role)))
        }
}
