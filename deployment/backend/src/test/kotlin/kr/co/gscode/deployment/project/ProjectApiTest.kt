package kr.co.gscode.deployment.project

import kr.co.gscode.deployment.TestcontainersConfiguration
import kr.co.gscode.deployment.global.auth.HeaderCurrentMemberProvider.Companion.MEMBER_ID_HEADER
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** PROJ-02·03·04 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ProjectApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var memberId = 0L
    private var templateId = 0L
    private var dataSourceId = 0L

    @BeforeEach
    fun setUp() {
        memberId = insertMember("developer", "ACTIVE")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name)
                VALUES ('ATHENA_TABLE', 'sample.sales', '{READ}', '판매 실적') RETURNING data_source_id
                """.trimIndent(),
            )
    }

    @Test
    fun `프로젝트를 등록하면 201과 Location, 상세 정보를 응답한다`() {
        val result =
            createProject(body(dataSourceIds = "[$dataSourceId, $dataSourceId]")).andExpect {
                status { isCreated() }
                header { exists("Location") }
                jsonPath("$.data.name") { value("유류 재고 대시보드") }
                jsonPath("$.data.domain") { value("oil-stock") }
                jsonPath("$.data.type") { value("FE_BE") }
                jsonPath("$.data.category") { value("DASHBOARD") }
                jsonPath("$.data.status") { value("DEVELOPING") }
                jsonPath("$.data.owner.memberId") { value(memberId) }
                jsonPath("$.data.template.templateId") { value(templateId) }
                jsonPath("$.data.dataSources.length()") { value(1) }
                jsonPath("$.data.dataSources[0].displayName") { value("판매 실적") }
                jsonPath("$.data.dataSources[0].grantedAt") { value(null) }
                jsonPath("$.data.repoUrl") { value(null) }
                jsonPath("$.data.serviceUrl") { value("https://oil-stock.gscode.co.kr") }
                jsonPath("$.data.devServiceUrl") { value("https://oil-stock-dev.gscode.co.kr") }
                jsonPath("$.data.createdAt") { isString() }
            }
        val location = result.andReturn().response.getHeader("Location")
        val projectId = jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'oil-stock'", Long::class.java)
        assertEquals("/api/v1/projects/$projectId", location)
        assertNull(jdbcTemplate.queryForObject("SELECT granted_at FROM app_data_source", Any::class.java))
    }

    @Test
    fun `등록한 프로젝트를 상세 조회할 수 있다`() {
        createProject(body())
        val projectId = jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'oil-stock'", Long::class.java)

        mockMvc
            .get("/api/v1/projects/$projectId") { header(MEMBER_ID_HEADER, memberId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.projectId") { value(projectId) }
                jsonPath("$.data.owner.name") { value("developer") }
            }
    }

    @Test
    fun `없는 프로젝트는 ERR-PROJ-01로 응답한다`() {
        mockMvc
            .get("/api/v1/projects/999999") { header(MEMBER_ID_HEADER, memberId) }
            .andExpect { error(404, "ERR-PROJ-01") }
    }

    @Test
    fun `이름이나 도메인이 폐기되지 않은 앱과 겹치면 409로 응답한다`() {
        createProject(body()).andExpect { status { isCreated() } }

        createProject(body(domain = "other-domain")).andExpect { error(409, "ERR-PROJ-02") }
        createProject(body(name = "다른 이름")).andExpect { error(409, "ERR-PROJ-04") }
    }

    @Test
    fun `폐기된 앱의 이름과 도메인은 다시 쓸 수 있다`() {
        createProject(body()).andExpect { status { isCreated() } }
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED'")

        createProject(body()).andExpect { status { isCreated() } }
    }

    @Test
    fun `1인당 폐기되지 않은 프로젝트는 5개까지 등록할 수 있다`() {
        repeat(5) { createProject(body(name = "앱 $it", domain = "app-$it")).andExpect { status { isCreated() } } }

        createProject(body(name = "앱 6", domain = "app-6")).andExpect { error(409, "ERR-PROJ-06") }

        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED' WHERE domain = 'app-0'")
        createProject(body(name = "앱 6", domain = "app-6")).andExpect { status { isCreated() } }
    }

    @Test
    fun `없거나 지원이 끝난 템플릿은 ERR-PROJ-03으로 응답한다`() {
        createProject(body(templateId = 999999)).andExpect { error(404, "ERR-PROJ-03") }

        jdbcTemplate.update("UPDATE template SET status = 'DEPRECATED'")
        createProject(body()).andExpect { error(404, "ERR-PROJ-03") }
    }

    @Test
    fun `없는 데이터 소스는 ERR-PROJ-05로 응답한다`() {
        createProject(body(dataSourceIds = "[$dataSourceId, 999999]")).andExpect { error(404, "ERR-PROJ-05") }
    }

    @Test
    fun `요청 값이 틀리면 400과 문제가 된 필드를 담는다`() {
        createProject("""{"domain": "Oil_Stock", "type": "FE_BE", "category": "DASHBOARD", "templateId": $templateId}""")
            .andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[?(@.field == 'name')].reason") { value("필수 값입니다.") }
                jsonPath("$.error.fields[?(@.field == 'domain')]") { exists() }
            }
        createProject(body(domain = "oil-dev")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("domain") }
        }
        createProject(body().replace("FE_BE", "UNKNOWN")).andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `로그인하지 않았거나 비활성 회원이면 401로 응답한다`() {
        mockMvc
            .post("/api/v1/projects") {
                contentType = MediaType.APPLICATION_JSON
                content = body()
            }.andExpect { error(401, "ERR-COMMON-02") }

        val inactiveId = insertMember("inactive", "INACTIVE")
        createProject(body(), inactiveId).andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `도메인 확인은 형식 오류, 예약어, 중복을 구분해 응답한다`() {
        createProject(body()).andExpect { status { isCreated() } }

        checkDomain("new-app").andExpect {
            status { isOk() }
            jsonPath("$.data.available") { value(true) }
            jsonPath("$.data.reason") { value(null) }
            jsonPath("$.data.serviceUrl") { value("https://new-app.gscode.co.kr") }
        }
        checkDomain("Oil").andExpect {
            jsonPath("$.data.available") { value(false) }
            jsonPath("$.data.reason") { value("INVALID_FORMAT") }
            jsonPath("$.data.serviceUrl") { value(null) }
        }
        checkDomain("admin").andExpect { jsonPath("$.data.reason") { value("RESERVED") } }
        checkDomain("oil-stock").andExpect { jsonPath("$.data.reason") { value("DUPLICATED") } }
    }

    private fun createProject(
        content: String,
        asMember: Long = memberId,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects") {
            header(MEMBER_ID_HEADER, asMember)
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun checkDomain(domain: String): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/domain-check") {
            header(MEMBER_ID_HEADER, memberId)
            param("domain", domain)
        }

    private fun body(
        name: String = "유류 재고 대시보드",
        domain: String = "oil-stock",
        templateId: Long = this.templateId,
        dataSourceIds: String = "[$dataSourceId]",
    ) = """
        {
          "name": "$name",
          "domain": "$domain",
          "type": "FE_BE",
          "category": "DASHBOARD",
          "description": "주유소별 유류 재고를 보는 대시보드",
          "templateId": $templateId,
          "dataSourceIds": $dataSourceIds
        }
        """.trimIndent()

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun insertMember(
        name: String,
        status: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, employee_no, email, status)
            VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$status') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
