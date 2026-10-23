package kr.co.gscode.management

import kr.co.gscode.common.auth.PlatformPrincipal
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import javax.sql.DataSource
import kotlin.test.assertEquals

class OpsApplicationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var jwtDecoder: JwtDecoder

    @Test
    fun `헬스체크가 UP을 반환한다`() {
        mockMvc
            .get("/actuator/health")
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("UP") }
            }
    }

    @Test
    fun `OpenAPI 문서를 제공한다`() {
        mockMvc
            .get("/v3/api-docs")
            .andExpect {
                status { isOk() }
                jsonPath("$.info.title") { value("GSCode 운영 관리 API") }
                jsonPath("$.components.securitySchemes.bearerAuth.scheme") { value("bearer") }
                jsonPath("$.security[0].bearerAuth") { exists() }
            }
    }

    @Test
    fun `앱이 시작하면 schema_sql로 테이블 12개와 외래키 16개가 만들어진다`() {
        val tables =
            jdbcTemplate.queryForList(
                "select table_name from information_schema.tables where table_schema = 'public' order by table_name",
                String::class.java,
            )
        val foreignKeyCount =
            jdbcTemplate.queryForObject(
                "select count(*) from information_schema.table_constraints " +
                    "where table_schema = 'public' and constraint_type = 'FOREIGN KEY'",
                Int::class.java,
            )

        assertEquals(EXPECTED_TABLES, tables)
        assertEquals(16, foreignKeyCount)
    }

    @Test
    fun `schema_sql의 한국어 주석이 깨지지 않고 저장된다`() {
        val comment =
            jdbcTemplate.queryForObject(
                "select col_description('member'::regclass, " +
                    "(select attnum from pg_attribute where attrelid = 'member'::regclass and attname = 'role'))",
                String::class.java,
            )

        assertEquals("역할(DEVELOPER/REVIEWER/ADMIN)", comment)
    }

    @Test
    fun `schema_sql을 다시 실행해도 실패하지 않는다`() {
        ResourceDatabasePopulator(ClassPathResource("schema.sql"))
            .apply {
                setSqlScriptEncoding("UTF-8")
                setSeparator("@@")
            }.execute(dataSource)

        val foreignKeyCount =
            jdbcTemplate.queryForObject(
                "select count(*) from information_schema.table_constraints " +
                    "where table_schema = 'public' and constraint_type = 'FOREIGN KEY'",
                Int::class.java,
            )
        assertEquals(16, foreignKeyCount)
    }

    @Test
    fun `플랫폼 JWT에서 회원 ID와 역할을 읽는다`() {
        val principal = PlatformPrincipal.from(jwtDecoder.decode(TestPlatformJwts.accessToken(42, setOf(PlatformRole.ADMIN))))

        assertEquals(42, principal.memberId)
        assertEquals(setOf(PlatformRole.ADMIN), principal.roles)
    }

    @Test
    fun `권한 규칙을 정하기 전이라 토큰이 없어도 통과하고, 잘못된 토큰은 401이다`() {
        mockMvc.get("/actuator/health").andExpect { status { isOk() } }
        mockMvc
            .get("/actuator/health") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(42)) }
            .andExpect { status { isOk() } }
        mockMvc
            .get("/actuator/health") { header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt") }
            .andExpect { status { isUnauthorized() } }
    }

    companion object {
        private val EXPECTED_TABLES =
            listOf(
                "agent_client_connection",
                "app",
                "app_daily_access",
                "app_data_source",
                "app_health",
                "data_source",
                "lifecycle_event",
                "member",
                "notification",
                "publish_request",
                "publish_request_data_source",
                "template",
            )
    }
}
