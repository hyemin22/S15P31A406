package kr.co.gscode.deployment.accessscope

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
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
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SCOPE-01 공개 범위 부서 목록과 SCOPE-02 공개 범위 사용자 확인 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다.
 * 트랜잭션을 쓰지 않는 다른 테스트가 남긴 회원이 있을 수 있어, 이 테스트의 값에는 고유한 접미사를 붙여 거릅니다.
 */
@IntegrationTest
@Transactional
class AccessScopeApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) {
    private val suffix = UUID.randomUUID().toString().take(8)
    private var meId = 0L

    @BeforeEach
    fun setUp() {
        meId = insertMember("me", null, "me@example.com")
    }

    @Test
    fun `SCOPE-01 활동 중인 회원의 부서 이름만 이름순으로 주고 인원 수는 주지 않는다`() {
        insertMember("김가", "나팀$suffix", "a-$suffix@example.com")
        insertMember("김나", "나팀$suffix", "b-$suffix@example.com")
        insertMember("김다", "가팀$suffix", "c-$suffix@example.com")
        insertMember("퇴사자", "퇴사팀$suffix", "d-$suffix@example.com", "INACTIVE")
        insertMember("공백", "   ", "e-$suffix@example.com")
        insertMember("빈칸", "", "f-$suffix@example.com")

        val body =
            jsonMapper.readTree(
                get("/api/v1/access-scope/departments")
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response.contentAsString,
            )
        val items = body.path("data").values()
        val departments = items.map { it.path("department").asString() }
        assertEquals(listOf("가팀$suffix", "나팀$suffix"), departments.filter { it.endsWith(suffix) })
        assertTrue(departments.none { it.isBlank() })
        assertTrue(items.all { it.propertyNames().toSet() == setOf("department") }, body.toString())
    }

    @Test
    fun `SCOPE-02 이름과 사번이 모두 맞는 활동 중인 회원 한 명만 이메일 없이 준다`() {
        val kim = insertMember("김철수", "재무팀$suffix", "kim@example.com", employeeNo = "A$suffix")
        insertMember("김철수", "영업팀$suffix", "kim2@example.com", employeeNo = "B$suffix")

        // 앞뒤 공백을 지우고, 사번의 영문 대소문자는 가리지 않는다.
        val body =
            jsonMapper.readTree(
                find("  김철수 ", " a${suffix.uppercase()} ")
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response.contentAsString,
            )
        val data = body.path("data")
        assertTrue(data.isObject, body.toString())
        assertTrue(data.path("found").asBoolean())
        assertEquals(setOf("memberId", "name", "department"), data.path("member").propertyNames().toSet())
        assertEquals(kim, data.path("member").path("memberId").asLong())
        assertEquals("김철수", data.path("member").path("name").asString())
        assertEquals("재무팀$suffix", data.path("member").path("department").asString())
        assertFalse(body.toString().contains("kim@example.com"))
    }

    @Test
    fun `SCOPE-02 일부 글자·이름만·사번만·부서·이메일·비활성 회원으로는 찾지 못하고 모두 같은 응답이다`() {
        insertMember("김철수", "재무팀$suffix", "kim-$suffix@example.com", employeeNo = "E$suffix")
        insertMember("최퇴사", "재무팀$suffix", "choi-$suffix@example.com", "INACTIVE", employeeNo = "F$suffix")
        insertMember("박사번없음", "재무팀$suffix", "park-$suffix@example.com")

        listOf(
            "김철" to "E$suffix",
            "김철수" to "E${suffix.dropLast(1)}",
            "김철수" to "X$suffix",
            "이영희" to "E$suffix",
            "김철수" to "재무팀$suffix",
            "재무팀$suffix" to "E$suffix",
            "kim-$suffix@example.com" to "E$suffix",
            "김철수" to "kim-$suffix@example.com",
            "김철수" to "%",
            "%" to "%",
            "최퇴사" to "F$suffix",
            "박사번없음" to "null",
        ).forEachIndexed { index, (name, employeeNo) ->
            // 확인 횟수 제한에 걸리지 않도록 부르는 회원을 바꾼다.
            val requester = insertMember("확인자$index", null, "requester-$index-$suffix@example.com")
            find(name, employeeNo, requester).andExpect {
                status { isOk() }
                jsonPath("$.data.found") { value(false) }
                jsonPath("$.data.member") { value(null) }
            }
        }
    }

    @Test
    fun `SCOPE-02 이름이나 사번이 없거나 공백이거나 너무 길면 400이고 로그인하지 않으면 401이다`() {
        mockMvc
            .get("/api/v1/access-scope/member") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId))
                param("name", "김철수")
            }.andExpect { invalid("employeeNo", "필수 값입니다.") }
        find("  ", "A1").andExpect { invalid("name", "이름을 입력하세요.") }
        find("김철수", " ").andExpect { invalid("employeeNo", "사번을 입력하세요.") }
        find("가".repeat(101), "A1").andExpect { invalid("name", "100자 이하여야 합니다.") }
        find("김철수", "1".repeat(51)).andExpect { invalid("employeeNo", "50자 이하여야 합니다.") }
        mockMvc.get("/api/v1/access-scope/member?name=kim&employeeNo=1").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/access-scope/departments").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `SCOPE-02 예전 검색 주소는 없다`() {
        get("/api/v1/access-scope/members?keyword=kim").andExpect { status { isNotFound() } }
    }

    @Test
    fun `SCOPE-02 같은 회원이 짧은 시간에 10번을 넘게 확인하면 429이고 다른 회원은 그대로 확인한다`() {
        val other = insertMember("다른사람", null, "other-$suffix@example.com")
        // 1분 경계를 넘어도 한 구간에는 한도를 넘는 호출이 생기도록 한도의 두 배보다 하나 더 부른다. 정확한 경계는 MemberLookupLimiterTest가 본다.
        val limited =
            (0..MemberLookupLimiter.LOOKUPS_PER_MINUTE * 2)
                .map {
                    find("없는사람", "Z$it").andReturn().response
                }.filter { it.status == 429 }
        assertTrue(limited.isNotEmpty())
        assertTrue(limited.all { it.contentAsString.contains("ERR-SCOPE-01") })
        find("없는사람", "Z", other).andExpect { status { isOk() } }
    }

    private fun find(
        name: String,
        employeeNo: String,
        asMember: Long = meId,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/access-scope/member") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            param("name", name)
            param("employeeNo", employeeNo)
        }

    private fun get(path: String): ResultActionsDsl = mockMvc.get(path) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId)) }

    private fun MockMvcResultMatchersDsl.invalid(
        field: String,
        reason: String,
    ) {
        status { isBadRequest() }
        jsonPath("$.error.code") { value("ERR-COMMON-01") }
        jsonPath("$.error.fields[0].field") { value(field) }
        jsonPath("$.error.fields[0].reason") { value(reason) }
    }

    private fun insertMember(
        name: String,
        department: String?,
        email: String,
        status: String = "ACTIVE",
        employeeNo: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO member (name, sso_subject, email, department, status, employee_no)
                VALUES (?, ?, ?, ?, ?::member_status, ?) RETURNING member_id
                """.trimIndent(),
                Long::class.java,
                name,
                "sso-" + UUID.randomUUID(),
                email,
                department,
                status,
                employeeNo,
            ),
        )
}
