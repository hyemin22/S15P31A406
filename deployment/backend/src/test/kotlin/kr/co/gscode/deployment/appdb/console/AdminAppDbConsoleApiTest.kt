package kr.co.gscode.deployment.appdb.console

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 관리자 SQL 콘솔(SQL-02)과 공간 정리(ADB-03)를 실제 PostgreSQL 16(테스트 컨테이너)의 앱 DB로 확인합니다(S15P31A406-349).
 * 담당자 콘솔 테스트([AppDbConsoleApiTest])와 같은 방식으로 앱 DB 기능을 켠 [AppDatabaseService]를 넣습니다.
 */
@IntegrationTest
@Import(AppDbConsoleApiTest.EnabledAppDb::class)
class AdminAppDbConsoleApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private var ownerId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        ensureProvisioner()
        ownerId = insertMember("owner", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = id("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId = insertApp("weather")
    }

    @AfterEach
    fun cleanUp() {
        jdbcTemplate.queryForList("SELECT DISTINCT app_id FROM app_database", Long::class.java).filterNotNull().forEach { appId ->
            runCatching { appDatabaseService.deleteApp(appId) }
        }
        listOf("app_sql_audit", "app_database", "publish_request", "app", "template", "member").forEach {
            jdbcTemplate.update("DELETE FROM $it")
        }
    }

    @Test
    fun `관리자는 관리 계정으로 직접 로그인해 DDL·DML을 실행하고 감사에 ADMIN으로 남는다`() {
        activeDatabase(projectId, AppDbEnv.DEV)

        query("dev", """{"sql": "SELECT current_user AS u, session_user AS s, current_setting('statement_timeout') AS t"}""").andExpect {
            status { isOk() }
            // SET ROLE 없이 관리 계정 자체로 로그인했고, 문장 시간은 관리자 한도(60초)입니다.
            jsonPath("$.data.rows[0][0]") { value(AppDbNames.role(projectId, AppDbEnv.DEV, AppDbAccount.ADMIN)) }
            jsonPath("$.data.rows[0][1]") { value(AppDbNames.role(projectId, AppDbEnv.DEV, AppDbAccount.ADMIN)) }
            jsonPath("$.data.rows[0][2]") { value("1min") }
        }
        query("dev", """{"sql": "CREATE TABLE items (id bigserial PRIMARY KEY, name text NOT NULL)"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.hasResultSet") { value(false) }
        }
        query("dev", """{"sql": "INSERT INTO items (name) VALUES ('a')"}""").andExpect { jsonPath("$.data.rowCount") { value(1) } }

        tables("dev").andExpect {
            status { isOk() }
            jsonPath("$.data.tables[0].name") { value("items") }
        }
        databaseStatus().andExpect {
            status { isOk() }
            jsonPath("$.data.databases[0].exists") { value(true) }
        }
        logs().andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(3) }
            jsonPath("$.data[0].account") { value("ADMIN") }
            jsonPath("$.data[0].memberName") { value("admin") }
            jsonPath("$.data[0].statement") { value("INSERT INTO items (name) VALUES ('a')") }
        }
        // 담당 현업자도 포털에서 관리자가 실행한 기록을 봅니다.
        mockMvc
            .get("/api/v1/projects/$projectId/database/query-logs") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId, setOf(PlatformRole.DEVELOPER)))
            }.andExpect { jsonPath("$.data[2].account") { value("ADMIN") } }
        assertEquals(
            listOf("ADMIN 203.0.113.9"),
            jdbcTemplate.queryForList("SELECT DISTINCT account || ' ' || client_ip FROM app_sql_audit", String::class.java),
        )
    }

    @Test
    fun `관리자 경로는 관리자만 부르고 토큰이 관리자여도 지금 역할이 관리자가 아니면 거절한다`() {
        activeDatabase(projectId, AppDbEnv.DEV)
        val demoted = insertMember("demoted", "DEVELOPER")

        listOf(ownerId to setOf(PlatformRole.DEVELOPER), demoted to setOf(PlatformRole.ADMIN)).forEach { (memberId, roles) ->
            query("dev", """{"sql": "SELECT 1"}""", memberId, roles).andExpect {
                status { isForbidden() }
                jsonPath("$.error.code") { value("ERR-COMMON-03") }
            }
            vacuum("dev", """{"table": "items"}""", memberId, roles).andExpect { status { isForbidden() } }
            databaseStatus(memberId, roles).andExpect { status { isForbidden() } }
            tables("dev", memberId, roles).andExpect { status { isForbidden() } }
            logs(memberId, roles).andExpect { status { isForbidden() } }
        }
        assertEquals(0, count("SELECT count(*) FROM app_sql_audit"))
    }

    @Test
    fun `관리 계정은 그 앱 DB 밖의 다른 앱 DB·공개 DB·플랫폼 DB에 닿지 못한다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        val otherApp = insertApp("sales")
        val otherDev = activeDatabase(otherApp, AppDbEnv.DEV)

        query("dev", """{"sql": "SELECT * FROM ${otherDev.name}.public.items"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-ADB-05") }
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 0A000")) }
        }
        query("dev", """{"sql": "SELECT * FROM app_database"}""").andExpect {
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 42P01")) }
        }
        query("dev", """{"sql": "SELECT has_database_privilege('${otherDev.name}', 'CONNECT')"}""").andExpect {
            jsonPath("$.data.rows[0][0]") { value("f") }
        }
        // 역할을 만들거나 바꾸지 못하고, SET ROLE은 DB에 보내지 않고 거절합니다.
        query("dev", """{"sql": "CREATE ROLE intruder"}""").andExpect {
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 42501")) }
        }
        query("dev", """{"sql": "SET ROLE gscode_app_provisioner"}""").andExpect { jsonPath("$.error.code") { value("ERR-ADB-04") } }

        // 이 앱의 확인용 관리 계정으로 다른 앱 DB·이 앱의 공개 DB·플랫폼 DB·기본 DB에 로그인하면 모두 CONNECT 권한이 없습니다.
        listOf(otherDev.name, prod.name, postgres.databaseName, "postgres").forEach { database ->
            val error =
                assertFailsWith<SQLException>(database) {
                    appDatabaseService.connect(dev.copy(name = database), AppDbAccount.ADMIN).close()
                }
            assertEquals("42501", error.sqlState, database)
        }
    }

    @Test
    fun `공개 DB는 관리자도 쓰기 전에 확인을 거친다`() {
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        admin(prod) { it.createStatement().execute("CREATE TABLE items (id int)") }

        query("prod", """{"sql": "SELECT count(*) FROM items"}""").andExpect { jsonPath("$.data.write") { value(false) } }
        query("prod", """{"sql": "ALTER TABLE items ADD COLUMN memo text"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-03") }
        }
        query("prod", """{"sql": "ALTER TABLE items ADD COLUMN memo text", "confirmWrite": true}""").andExpect {
            status { isOk() }
            jsonPath("$.data.write") { value(true) }
        }
        assertEquals(
            listOf("false 00000", "true 25006", "true 00000"),
            jdbcTemplate.queryForList(
                "SELECT is_write || ' ' || sqlstate FROM app_sql_audit WHERE account = 'ADMIN' ORDER BY app_sql_audit_id",
                String::class.java,
            ),
        )
    }

    @Test
    fun `공간 정리는 테이블마다 VACUUM FULL로 파일을 줄이고 크기와 감사를 남긴다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        admin(dev) {
            it.createStatement().execute("CREATE TABLE \"Big Items\" (id int, payload text)")
            it.createStatement().execute("INSERT INTO \"Big Items\" SELECT g, repeat('x', 500) FROM generate_series(1, 5000) g")
            it.createStatement().execute("DELETE FROM \"Big Items\"")
        }

        vacuum("dev", """{"table": "Big Items"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.env") { value("DEV") }
            jsonPath("$.data.table") { value("Big Items") }
        }
        val audit =
            jdbcTemplate.queryForMap("SELECT statement, account::text AS account, is_write, sqlstate FROM app_sql_audit")
        assertEquals("VACUUM FULL public.\"Big Items\"", audit["statement"])
        assertEquals("ADMIN", audit["account"])
        assertEquals("00000", audit["sqlstate"])
        // 지운 행이 차지하던 파일이 줄었고, ADB-01의 크기도 바로 바뀝니다.
        assertEquals(0L, admin(dev) { size(it, "SELECT pg_relation_size('\"Big Items\"')") })
        assertTrue(count("SELECT count(*) FROM app_database WHERE app_database_id = ${dev.id} AND size_bytes > 0") == 1)

        vacuum("dev", """{"table": "missing"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("table") }
        }
        vacuum("dev", """{"table": " "}""").andExpect { jsonPath("$.error.code") { value("ERR-COMMON-01") } }
        assertEquals(1, count("SELECT count(*) FROM app_sql_audit WHERE sqlstate IS NULL"))
    }

    @Test
    fun `공개 승인 전환 중에는 공개 DB를 정리하지 않는다`() {
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        admin(prod) { it.createStatement().execute("CREATE TABLE items (id int)") }
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, promotion_step, promotion_step_at)
            VALUES (?, ?, 'registry/apps/weather@sha256:a', '변경', 'PROMOTING', 'CLONE', CURRENT_TIMESTAMP)
            """.trimIndent(),
            projectId,
            ownerId,
        )

        vacuum("prod", """{"table": "items"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-08") }
        }
        query(
            "prod",
            """{"sql": "DROP TABLE items", "confirmWrite": true}""",
        ).andExpect { jsonPath("$.error.code") { value("ERR-ADB-08") } }
    }

    private fun activeDatabase(
        appId: Long,
        env: AppDbEnv,
    ): AppDatabase {
        appDatabaseService.prepareApp(appId)
        val database = appDatabaseService.reserve(appId, env)
        appDatabaseService.build(database.id)
        appDatabaseService.activate(database.id)
        return database
    }

    private fun <T> admin(
        database: AppDatabase,
        block: (Connection) -> T,
    ): T = appDatabaseService.connect(database, AppDbAccount.ADMIN).use(block)

    private fun size(
        connection: Connection,
        sql: String,
    ): Long =
        connection.createStatement().executeQuery(sql).use {
            it.next()
            it.getLong(1)
        }

    private fun base() = "/api/v1/admin/projects/$projectId/database"

    private fun query(
        env: String,
        body: String,
        asMember: Long = adminId,
        roles: Set<PlatformRole> = ADMIN_ROLES,
    ): ResultActionsDsl =
        mockMvc.post("${base()}/$env/query") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles))
            header("X-Forwarded-For", "203.0.113.9, 10.0.0.1")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun vacuum(
        env: String,
        body: String,
        asMember: Long = adminId,
        roles: Set<PlatformRole> = ADMIN_ROLES,
    ): ResultActionsDsl =
        mockMvc.post("${base()}/$env/vacuum") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles))
            header("X-Forwarded-For", "203.0.113.9, 10.0.0.1")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun databaseStatus(
        asMember: Long = adminId,
        roles: Set<PlatformRole> = ADMIN_ROLES,
    ): ResultActionsDsl = mockMvc.get(base()) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles)) }

    private fun tables(
        env: String,
        asMember: Long = adminId,
        roles: Set<PlatformRole> = ADMIN_ROLES,
    ): ResultActionsDsl =
        mockMvc.get("${base()}/$env/tables") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles)) }

    private fun logs(
        asMember: Long = adminId,
        roles: Set<PlatformRole> = ADMIN_ROLES,
    ): ResultActionsDsl =
        mockMvc.get("${base()}/query-logs?env=dev") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles)) }

    /** DB 변경 0010 「운영 계정 SQL」의 로컬판입니다(AppDbConsoleApiTest와 같음). */
    private fun ensureProvisioner() {
        if (count("SELECT count(*) FROM pg_roles WHERE rolname = 'gscode_app_provisioner'") == 1) return
        listOf(
            "CREATE ROLE gscode_app_provisioner WITH LOGIN CREATEDB CREATEROLE PASSWORD '$PROVISIONER_PASSWORD'",
            "GRANT pg_signal_backend TO gscode_app_provisioner",
            "ALTER ROLE gscode_app_provisioner SET createrole_self_grant = 'set'",
            "REVOKE CONNECT, TEMP ON DATABASE postgres FROM PUBLIC",
            "REVOKE CONNECT, TEMP ON DATABASE ${postgres.databaseName} FROM PUBLIC",
            "GRANT CONNECT ON DATABASE postgres TO gscode_app_provisioner",
            "GRANT SET ON PARAMETER temp_file_limit, log_min_duration_statement TO gscode_app_provisioner",
        ).forEach(jdbcTemplate::execute)
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long {
        val suffix = UUID.randomUUID().toString().take(8)
        return id(
            """
            INSERT INTO member (name, sso_subject, employee_no, email, role)
            VALUES ('$name', 'sso-$suffix', 'EMP-$suffix', '$suffix@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )
    }

    private fun insertApp(domain: String): Long =
        id(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status)
            VALUES ('$domain', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, '$domain', 'DEVELOPING') RETURNING app_id
            """.trimIndent(),
        )

    private fun id(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun count(sql: String): Int = checkNotNull(jdbcTemplate.queryForObject(sql, Int::class.java))

    private companion object {
        /** [AppDbConsoleApiTest.EnabledAppDb]가 쓰는 값과 같습니다. */
        const val PROVISIONER_PASSWORD = "local-provisioner-password"
        val ADMIN_ROLES = setOf(PlatformRole.ADMIN)
    }
}
