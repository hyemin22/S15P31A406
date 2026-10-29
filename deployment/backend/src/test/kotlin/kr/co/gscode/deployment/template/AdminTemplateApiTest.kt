package kr.co.gscode.deployment.template

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** TMPL-04·05 관리자 템플릿 관리 통합 테스트입니다(S15P31A406-358). 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class AdminTemplateApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var adminId = 0L
    private var developerId = 0L
    private var frontendId = 0L
    private var fullstackId = 0L

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        adminId = insertMember("admin", "ADMIN")
        developerId = insertMember("developer", "DEVELOPER")
        frontendId = insertTemplate("frontend", "https://gitlab.example.com/gscode/template-dashboard", description = "조회 화면")
        fullstackId = insertTemplate("fullstack", "https://gitlab.example.com/gscode/template-fullstack")
    }

    @Test
    fun `관리자 목록은 지원이 끝난 템플릿도 등록 순으로 보여 주고 앱 타입과 쓰는 앱 수를 담는다`() {
        val legacyId = insertTemplate("legacy", "test/legacy", status = "DEPRECATED")
        insertApp(frontendId, "sales-a")
        insertApp(frontendId, "sales-b")
        // 폐기된 앱은 세지 않습니다.
        insertApp(frontendId, "sales-c", status = "DISPOSED")
        insertApp(legacyId, "old-app", status = "STOPPED")

        list().andExpect {
            status { isOk() }
            jsonPath("$.data[*].name") { value(contains("frontend", "fullstack", "legacy")) }
            jsonPath("$.data[0].templateId") { value(frontendId) }
            jsonPath("$.data[0].description") { value("조회 화면") }
            jsonPath("$.data[0].repoUrl") { value("https://gitlab.example.com/gscode/template-dashboard") }
            jsonPath("$.data[0].status") { value("ACTIVE") }
            jsonPath("$.data[0].appType") { value("STATIC_WEBSITE") }
            jsonPath("$.data[0].appCount") { value(2) }
            jsonPath("$.data[0].updatedAt") { isString() }
            jsonPath("$.data[1].appType") { value("FE_BE") }
            jsonPath("$.data[1].appCount") { value(0) }
            jsonPath("$.data[2].status") { value("DEPRECATED") }
            // 앱 타입 대응이 없는 템플릿입니다.
            jsonPath("$.data[2].appType") { value(null) }
            jsonPath("$.data[2].appCount") { value(1) }
        }
    }

    @Test
    fun `관리자가 아니면 목록과 수정이 403이다`() {
        val reviewerId = insertMember("reviewer", "REVIEWER")

        listOf(developerId, reviewerId).forEach { memberId ->
            list(memberId).andExpect { error(403, "ERR-COMMON-03") }
            update(frontendId, body(status = "DEPRECATED"), memberId).andExpect { error(403, "ERR-COMMON-03") }
        }
        // 본문이 틀려도 권한부터 막습니다.
        update(frontendId, "{}", developerId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals("ACTIVE", statusOf(frontendId))
    }

    @Test
    fun `토큰의 역할이 관리자여도 DB의 현재 역할이 관리자가 아니면 403이다`() {
        mockMvc
            .get("/api/v1/admin/templates") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(developerId, setOf(PlatformRole.ADMIN)))
            }.andExpect { error(403, "ERR-COMMON-03") }
    }

    @Test
    fun `로그인하지 않으면 401이다`() {
        mockMvc.get("/api/v1/admin/templates").andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `설명과 상태를 고치면 수정한 항목을 응답하고 저장소가 같으면 GitLab을 확인하지 않는다`() {
        update(frontendId, body(description = "  차트 · 표 조회 화면  ", repoUrl = "https://gitlab.example.com/gscode/template-dashboard.git"))
            .andExpect {
                status { isOk() }
                jsonPath("$.data.templateId") { value(frontendId) }
                jsonPath("$.data.name") { value("frontend") }
                jsonPath("$.data.description") { value("차트 · 표 조회 화면") }
                jsonPath("$.data.repoUrl") { value("https://gitlab.example.com/gscode/template-dashboard") }
                jsonPath("$.data.status") { value("ACTIVE") }
                jsonPath("$.data.appType") { value("STATIC_WEBSITE") }
                jsonPath("$.data.updatedAt") { isString() }
            }
        // 빈 설명은 null로 저장합니다.
        update(frontendId, body(description = " ")).andExpect { jsonPath("$.data.description") { value(null) } }
    }

    @Test
    fun `지원을 끝내면 TMPL-01 목록에서 빠지고 다시 지원하면 돌아온다`() {
        update(fullstackId, body(status = "DEPRECATED", repoUrl = FULLSTACK_URL)).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("DEPRECATED") }
        }
        templates().andExpect { jsonPath("$.data[*].name") { value(contains("frontend")) } }
        list().andExpect { jsonPath("$.data[1].status") { value("DEPRECATED") } }

        update(fullstackId, body(status = "ACTIVE", repoUrl = FULLSTACK_URL)).andExpect { status { isOk() } }
        templates().andExpect { jsonPath("$.data[*].name") { value(contains("frontend", "fullstack")) } }
    }

    @Test
    fun `지원을 끝낸 템플릿으로는 새 프로젝트를 등록할 수 없다`() {
        update(frontendId, body(status = "DEPRECATED")).andExpect { status { isOk() } }

        createProject(frontendId).andExpect { error(404, "ERR-PROJ-03") }
    }

    @Test
    fun `마지막 지원 중 템플릿은 지원을 끝낼 수 없다`() {
        update(fullstackId, body(status = "DEPRECATED", repoUrl = FULLSTACK_URL)).andExpect { status { isOk() } }

        update(frontendId, body(status = "DEPRECATED")).andExpect {
            error(409, "ERR-TMPL-02")
            jsonPath("$.error.message") { value("지원 중인 템플릿이 하나는 있어야 합니다. 다른 템플릿을 먼저 지원 중으로 바꿔 주세요.") }
        }
        assertEquals("ACTIVE", statusOf(frontendId))
        // 이미 지원이 끝난 템플릿은 그대로 둘 수 있습니다.
        update(fullstackId, body(status = "DEPRECATED", repoUrl = FULLSTACK_URL, description = "예전 템플릿")).andExpect { status { isOk() } }
    }

    @Test
    fun `이름은 바꿀 수 없고 지금 이름을 그대로 보내는 것은 받아 준다`() {
        update(frontendId, body(name = "dashboard")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("name") }
            jsonPath("$.error.fields[0].reason") { value("템플릿 이름은 바꿀 수 없습니다. 앱 타입이 이름으로 정해집니다.") }
        }
        assertEquals(
            "frontend",
            jdbcTemplate.queryForObject("SELECT name FROM template WHERE template_id = ?", String::class.java, frontendId),
        )

        update(frontendId, body(name = "frontend", description = "바꾼 설명")).andExpect {
            status { isOk() }
            jsonPath("$.data.name") { value("frontend") }
        }
    }

    @Test
    fun `다른 저장소로 바꾸면 플랫폼 GitLab에서 읽을 수 있는지 확인하고 주소를 다듬어 저장한다`() {
        update(frontendId, body(repoUrl = "https://gitlab.example.com/gscode/template-dashboard-v2")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("repoUrl") }
            jsonPath("$.error.fields[0].reason") { value("플랫폼 GitLab 계정으로 읽을 수 없는 저장소입니다. 주소와 저장소 권한을 확인해 주세요.") }
        }

        val v2 = gitLab.addProject("gscode/template-dashboard-v2")
        update(frontendId, body(repoUrl = " https://gitlab.example.com/gscode/template-dashboard-v2/-/tree/main ")).andExpect {
            status { isOk() }
            jsonPath("$.data.repoUrl") { value("https://gitlab.example.com/gscode/template-dashboard-v2") }
        }
        // 프로젝트 등록이 새 저장소를 Fork합니다.
        createProject(frontendId).andExpect { status { isCreated() } }
        assertEquals(v2.id, gitLab.forkRequests.single().sourceProjectId)
    }

    @Test
    fun `저장소 주소는 플랫폼 GitLab의 https 프로젝트 주소여야 한다`() {
        listOf(
            "http://gitlab.example.com/gscode/template-dashboard",
            "gscode/template-dashboard",
            "https://github.com/gscode/template-dashboard",
            "https://gitlab.example.com/template-dashboard",
            "https://gitlab.example.com/gscode/템플릿",
        ).forEach { repoUrl ->
            update(frontendId, body(repoUrl = repoUrl)).andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[0].field") { value("repoUrl") }
                jsonPath("$.error.fields[0].reason") {
                    value("플랫폼 GitLab의 https 프로젝트 주소여야 합니다. 예: https://gitlab.example.com/group/project")
                }
            }
        }
    }

    @Test
    fun `필수 값이 없거나 상태가 틀리면 400이고 없는 템플릿은 ERR-TMPL-01이다`() {
        update(frontendId, """{"description": "설명"}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[?(@.field == 'repoUrl')].reason") { value("필수 값입니다.") }
            jsonPath("$.error.fields[?(@.field == 'status')].reason") { value("필수 값입니다.") }
        }
        update(frontendId, body(status = "REMOVED")).andExpect { error(400, "ERR-COMMON-01") }
        update(frontendId, body(description = "가".repeat(2001))).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("description") }
        }
        update(999999, body()).andExpect { error(404, "ERR-TMPL-01") }
    }

    private fun list(asMember: Long = adminId): ResultActionsDsl =
        mockMvc.get("/api/v1/admin/templates") { header(HttpHeaders.AUTHORIZATION, bearer(asMember)) }

    private fun templates(): ResultActionsDsl = mockMvc.get("/api/v1/templates") { header(HttpHeaders.AUTHORIZATION, bearer(developerId)) }

    private fun update(
        templateId: Long,
        content: String,
        asMember: Long = adminId,
    ): ResultActionsDsl =
        mockMvc.put("/api/v1/admin/templates/$templateId") {
            header(HttpHeaders.AUTHORIZATION, bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun createProject(templateId: Long): ResultActionsDsl =
        mockMvc.post("/api/v1/projects") {
            header(HttpHeaders.AUTHORIZATION, bearer(developerId))
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {"name": "판매 대시보드", "domain": "sales-board", "type": "STATIC_WEBSITE", "category": "DASHBOARD",
                 "templateId": $templateId, "dataSourceIds": []}
                """.trimIndent()
        }

    /** 토큰에는 DB와 같은 역할을 담습니다. */
    private fun bearer(memberId: Long): String {
        val role = jdbcTemplate.queryForObject("SELECT role::text FROM member WHERE member_id = ?", String::class.java, memberId)
        return TestPlatformJwts.bearer(memberId, setOf(PlatformRole.valueOf(checkNotNull(role))))
    }

    private fun body(
        description: String? = "조회 화면",
        repoUrl: String = FRONTEND_URL,
        status: String = "ACTIVE",
        name: String? = null,
    ) = """
        {
          "description": ${description?.let { "\"$it\"" } ?: "null"},
          "repoUrl": "$repoUrl",
          "status": "$status"${name?.let { ",\n  \"name\": \"$it\"" } ?: ""}
        }
        """.trimIndent()

    private fun statusOf(templateId: Long): String? =
        jdbcTemplate.queryForObject("SELECT status::text FROM template WHERE template_id = ?", String::class.java, templateId)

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

    private fun insertTemplate(
        name: String,
        repoUrl: String,
        status: String = "ACTIVE",
        description: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO template (name, repo_url, status, description) VALUES (?, ?, ?::template_status, ?) RETURNING template_id",
                Long::class.java,
                name,
                repoUrl,
                status,
                description,
            ),
        )

    private fun insertApp(
        templateId: Long,
        domain: String,
        status: String = "DEVELOPING",
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO app (name, type, category, status, owner_id, template_id, domain)
            VALUES (?, 'STATIC_WEBSITE', 'DASHBOARD', ?::app_status, ?, ?, ?)
            """.trimIndent(),
            domain,
            status,
            developerId,
            templateId,
            domain,
        )
    }

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val FRONTEND_URL = "https://gitlab.example.com/gscode/template-dashboard"
        const val FULLSTACK_URL = "https://gitlab.example.com/gscode/template-fullstack"
    }
}
