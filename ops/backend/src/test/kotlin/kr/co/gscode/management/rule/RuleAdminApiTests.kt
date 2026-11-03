package kr.co.gscode.management.rule

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.MemoryRuleStore
import kr.co.gscode.common.rules.TestRuleFiles
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/** 개발 규칙 조회(OPS-14, 기능 명세서 9.5)를 메모리 규칙 저장소와 실제 PostgreSQL(회원)로 검증합니다. */
class RuleAdminApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var store: MemoryRuleStore

    @Autowired
    lateinit var jsonMapper: JsonMapper

    private var adminId = 0L
    private var reviewerId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("관리자", "A-0001", "ADMIN")
        reviewerId = insertMember("박승인", "R-0001", "REVIEWER")
        store.objects.clear()
        store.unavailable = false
        // master CI가 올린 지금 규칙
        DeployedRules(store, jsonMapper).upload(TestRuleFiles.git(), COMMIT_SHA, Instant.parse("2026-11-03T01:00:00Z"))
    }

    @Test
    fun `지금 규칙의 목록과 원문, 올린 커밋과 시각을 준다`() {
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.uploaded") { value(true) }
            jsonPath("$.data.commitSha") { value(COMMIT_SHA) }
            jsonPath("$.data.uploadedAt") { value("2026-11-03T10:00:00+09:00") }
            jsonPath("$.data.rules.length()") { value(TestRuleFiles.git().size) }
            jsonPath("$.data.rules[0].ruleId") { value("G-01") }
            jsonPath("$.data.rules[0].path") { value("common/G-01.md") }
            jsonPath("$.data.rules[0].source") { value(TestRuleFiles.git().first { it.path == "common/G-01.md" }.source) }
            jsonPath("$.data.currentVersion") { doesNotExist() }
            jsonPath("$.data.latestCheckRef") { doesNotExist() }
        }
    }

    @Test
    fun `아직 올리지 않았으면 오류가 아니라 빈 목록으로 보여 준다`() {
        store.objects.clear()
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.uploaded") { value(false) }
            jsonPath("$.data.commitSha") { value(null) }
            jsonPath("$.data.rules.length()") { value(0) }
        }
    }

    @Test
    fun `규칙을 고치는 API는 없다`() {
        val admin = bearer(adminId)
        mockMvc.post("/api/v1/admin/rules/preview") { header(HttpHeaders.AUTHORIZATION, admin) }.andExpect { status { is4xxClientError() } }
        mockMvc
            .post(
                "/api/v1/admin/rules/versions",
            ) { header(HttpHeaders.AUTHORIZATION, admin) }
            .andExpect { status { is4xxClientError() } }
        mockMvc.delete("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, admin) }.andExpect {
            status { is4xxClientError() }
        }
    }

    @Test
    fun `관리자가 아니면 403이고 저장소 장애나 틀린 파일은 502다`() {
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId, PlatformRole.REVIEWER)) }.andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        mockMvc.get("/api/v1/admin/rules").andExpect { status { isUnauthorized() } }

        store.objects.remove("${DeployedRules.PREFIX}common/G-01.md")
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isBadGateway() }
            jsonPath("$.error.code") { value("ERR-COMMON-07") }
        }
        store.unavailable = true
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isBadGateway() }
            jsonPath("$.error.code") { value("ERR-COMMON-07") }
        }
    }

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

    private fun insertMember(
        name: String,
        fixtureKey: String,
        role: String,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO member (name, sso_subject, email, role, status) " +
                    "VALUES (?, ?, ?, ?::member_role, 'ACTIVE'::member_status) RETURNING member_id",
                Long::class.java,
                name,
                "sso-$fixtureKey",
                "$fixtureKey@example.com",
                role,
            ),
        )

    private companion object {
        const val COMMIT_SHA = "0123456789abcdef0123456789abcdef01234567"
    }
}
