package kr.co.gscode.deployment.accessscope

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.contains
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
import kotlin.test.assertTrue

/**
 * SCOPE-01 공개 범위 부서 목록과 SCOPE-02 공개 범위 사용자 검색 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다.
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
    fun `SCOPE-01 활동 중인 회원의 부서와 회원 수를 이름순으로 주고 빈 부서와 비활성 회원만 있는 부서는 뺀다`() {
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
        val departments = body.path("data").values().map { it.path("department").asString() to it.path("memberCount").asLong() }
        assertEquals(listOf("가팀$suffix" to 1L, "나팀$suffix" to 2L), departments.filter { it.first.endsWith(suffix) })
        assertTrue(departments.none { it.first.isBlank() })
    }

    @Test
    fun `SCOPE-02 이름·부서·이메일 부분 일치로 활동 중인 회원을 이름순으로 찾고 대소문자를 가리지 않는다`() {
        val kim = insertMember("김철수", "재무팀$suffix", "kim@example.com")
        val lee = insertMember("이영희", "영업팀", "LEE.$suffix@EXAMPLE.COM")
        val park = insertMember("박민수$suffix", null, "park@example.com")
        insertMember("최퇴사$suffix", "재무팀", "choi@example.com", "INACTIVE")

        search(suffix.uppercase()).andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(3) }
            jsonPath("$.data[*].memberId") { value(contains(kim.toInt(), park.toInt(), lee.toInt())) }
            jsonPath("$.data[0].name") { value("김철수") }
            jsonPath("$.data[0].department") { value("재무팀$suffix") }
            jsonPath("$.data[0].email") { value("kim@example.com") }
            jsonPath("$.data[1].department") { value(null) }
        }
    }

    @Test
    fun `SCOPE-02 퍼센트와 밑줄은 글자 그대로 찾고 최대 20명까지 준다`() {
        val percent = insertMember("할인%율$suffix", null, "p-$suffix@example.com")
        insertMember("할인x율$suffix", null, "q-$suffix@example.com")
        repeat(21) { insertMember("한도%02d$suffix".format(it), null, "limit-$it-$suffix@example.com") }

        search("%율$suffix").andExpect {
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].memberId") { value(percent) }
        }
        search("_율$suffix").andExpect { jsonPath("$.data.length()") { value(0) } }
        search("limit-").andExpect { jsonPath("$.data.length()") { value(20) } }
    }

    @Test
    fun `SCOPE-02 검색어가 없거나 공백이거나 너무 길면 400이고 로그인하지 않으면 401이다`() {
        get("/api/v1/access-scope/members").andExpect { invalidKeyword("필수 값입니다.") }
        search("  ").andExpect { invalidKeyword("검색어를 입력하세요.") }
        search("가".repeat(101)).andExpect { invalidKeyword("100자 이하여야 합니다.") }
        mockMvc.get("/api/v1/access-scope/members?keyword=kim").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/access-scope/departments").andExpect { status { isUnauthorized() } }
    }

    private fun search(keyword: String): ResultActionsDsl =
        mockMvc.get("/api/v1/access-scope/members") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId))
            param("keyword", keyword)
        }

    private fun get(path: String): ResultActionsDsl = mockMvc.get(path) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId)) }

    private fun MockMvcResultMatchersDsl.invalidKeyword(reason: String) {
        status { isBadRequest() }
        jsonPath("$.error.code") { value("ERR-COMMON-01") }
        jsonPath("$.error.fields[0].field") { value("keyword") }
        jsonPath("$.error.fields[0].reason") { value(reason) }
    }

    private fun insertMember(
        name: String,
        department: String?,
        email: String,
        status: String = "ACTIVE",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO member (name, sso_subject, email, department, status)
                VALUES (?, ?, ?, ?, ?::member_status) RETURNING member_id
                """.trimIndent(),
                Long::class.java,
                name,
                "sso-" + UUID.randomUUID(),
                email,
                department,
                status,
            ),
        )
}
