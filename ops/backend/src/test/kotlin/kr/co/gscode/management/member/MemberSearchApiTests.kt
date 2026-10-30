package kr.co.gscode.management.member

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get

/** 회원 검색(OPS-13, 기능 명세서 9.1.8)을 실제 PostgreSQL로 검증합니다. */
class MemberSearchApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private var adminId = 0L
    private var reviewerId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("관리자", "A-0001", "ADMIN")
        reviewerId = insertMember("박승인", "R-0001", "REVIEWER")
        insertMember("김철수", "E-1001", "DEVELOPER")
        insertMember("김영희", "E-1002", "DEVELOPER")
        insertMember("김퇴사", "E-1003", "DEVELOPER", status = "INACTIVE")
    }

    @Test
    fun `이름의 일부로 찾고 퇴사자는 빼며 이름순으로 준다`() {
        search("김").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(2) }
            jsonPath("$.data[0].name") { value("김영희") }
            jsonPath("$.data[0].email") { value("E-1002@example.com") }
            jsonPath("$.data[0].memberId") { isNumber() }
            jsonPath("$.data[1].name") { value("김철수") }
        }
    }

    @Test
    fun `이메일의 일부로 대소문자 없이 찾는다`() {
        search("e-1001").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].name") { value("김철수") }
        }
    }

    @Test
    fun `별도 사번과 부서로 검색하고 프로필 필드를 반환한다`() {
        jdbcTemplate.update("UPDATE member SET employee_no='TEST-001', department='Synthetic Department' WHERE name='김철수'")
        listOf("test-001", "synthetic department").forEach { keyword ->
            search(keyword).andExpect {
                status { isOk() }
                jsonPath("$.data.length()") { value(1) }
                jsonPath("$.data[0].name") { value("김철수") }
                jsonPath("$.data[0].employeeNo") { value("TEST-001") }
                jsonPath("$.data[0].department") { value("Synthetic Department") }
            }
        }
    }

    @Test
    fun `관리자·승인자도 후보로 찾을 수 있다`() {
        search("박승").andExpect {
            status { isOk() }
            jsonPath("$.data[0].name") { value("박승인") }
        }
    }

    @Test
    fun `검색어의 LIKE 와일드카드는 글자 그대로 찾는다`() {
        search("%").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(0) }
        }
        search("E_10").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(0) }
        }
    }

    @Test
    fun `최대 20명만 준다`() {
        (1..25).forEach { insertMember("이표본%02d".format(it), "S-%04d".format(it), "DEVELOPER") }

        search("이표본").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(20) }
            jsonPath("$.data[0].name") { value("이표본01") }
        }
    }

    @Test
    fun `검색어가 없거나 비었으면 400이다`() {
        search("  ").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
            jsonPath("$.error.fields[0].field") { value("keyword") }
        }
        mockMvc.get("/api/v1/admin/members") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `관리자가 아니면 403이다`() {
        search("김", bearer(reviewerId, PlatformRole.REVIEWER)).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
    }

    private fun search(
        keyword: String,
        authorization: String = bearer(adminId),
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/admin/members") {
            param("keyword", keyword)
            header(HttpHeaders.AUTHORIZATION, authorization)
        }

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

    private fun insertMember(
        name: String,
        fixtureKey: String,
        role: String,
        status: String = "ACTIVE",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO member (name, sso_subject, email, role, status) " +
                    "VALUES (?, ?, ?, ?::member_role, ?::member_status) RETURNING member_id",
                Long::class.java,
                name,
                "sso-$fixtureKey",
                "$fixtureKey@example.com",
                role,
                status,
            ),
        )
}
