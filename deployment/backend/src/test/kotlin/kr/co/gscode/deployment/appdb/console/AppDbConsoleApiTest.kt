package kr.co.gscode.deployment.appdb.console

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbConfiguration
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.AppDbWorkloadAccess
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 담당자 SQL 콘솔(ADB-01·02, SQL-01·03)을 실제 PostgreSQL 16(테스트 컨테이너)의 앱 DB로 확인합니다.
 * 앱 DB 기능을 켠 [AppDatabaseService](로컬 E2E와 같은 비밀번호 경로)를 [EnabledAppDb]로 바꿔 넣으므로 이 클래스만 컨테이너를 따로 씁니다.
 */
@IntegrationTest
class AppDbConsoleApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L

    @TestConfiguration(proxyBeanMethods = false)
    class EnabledAppDb {
        @Bean
        @Primary
        fun enabledAppDatabaseService(
            postgres: PostgreSQLContainer,
            repository: AppDatabaseRepository,
            jdbcTemplate: JdbcTemplate,
            transactionManager: PlatformTransactionManager,
        ): AppDatabaseService {
            postgres.start()
            val properties =
                AppDbProperties(
                    enabled = true,
                    auth = AppDbAuth.PASSWORD,
                    host = postgres.host,
                    port = postgres.getMappedPort(5432),
                    provisionerPassword = PROVISIONER_PASSWORD,
                    localPasswordKey = "test-local-password-key",
                )
            val transactions = TransactionTemplate(transactionManager)
            val runtime =
                AppDbConfiguration.runtime(
                    properties,
                    repository,
                    jdbcTemplate,
                    transactions,
                    JsonMapper.builder().build(),
                    freeStorage = { null },
                    workloadAccess = AppDbWorkloadAccess.None,
                )
            return AppDatabaseService(repository, transactions, runtime)
        }
    }

    @BeforeEach
    fun setUp() {
        ensureProvisioner()
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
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
    fun `담당 현업자는 테스트 DB에 조회·쓰기를 하고 실행마다 감사 기록이 남는다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        admin(dev) { it.createStatement().execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text NOT NULL)") }

        query("dev", """{"sql": "INSERT INTO items (name) VALUES ('a'), ('b');"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.env") { value("DEV") }
            jsonPath("$.data.hasResultSet") { value(false) }
            jsonPath("$.data.rowCount") { value(2) }
            jsonPath("$.data.write") { value(null) }
        }
        query("dev", """{"sql": "SELECT id, name FROM items ORDER BY id"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.hasResultSet") { value(true) }
            jsonPath("$.data.columns[0].name") { value("id") }
            jsonPath("$.data.columns[1].type") { value("text") }
            jsonPath("$.data.rows[1][1]") { value("b") }
            jsonPath("$.data.rowCount") { value(2) }
            jsonPath("$.data.truncated") { value(false) }
        }

        logs(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(2) }
            jsonPath("$.data[0].statement") { value("SELECT id, name FROM items ORDER BY id") }
            jsonPath("$.data[0].account") { value("RW") }
            jsonPath("$.data[0].memberName") { value("owner") }
            jsonPath("$.data[0].sqlState") { value("00000") }
            jsonPath("$.data[1].rowCount") { value(2) }
        }
        // 요청 IP는 믿는 프록시(ALB·Envoy)가 붙인 사용자 주소입니다. 요청자가 보낸 첫 값이 아닙니다. 기록은 바꿀 수 없습니다(트리거).
        assertEquals(
            listOf("203.0.113.7"),
            jdbcTemplate.queryForList("SELECT DISTINCT client_ip FROM app_sql_audit", String::class.java),
        )
        assertFailsWith<Exception> { jdbcTemplate.update("UPDATE app_sql_audit SET statement = 'x'") }
    }

    @Test
    fun `실행은 담당 현업자만 하고 관리자는 상태·스키마·기록만 본다`() {
        activeDatabase(projectId, AppDbEnv.DEV)

        query("dev", """{"sql": "SELECT 1"}""", asMember = adminId, roles = setOf(PlatformRole.ADMIN)).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        query("dev", """{"sql": "SELECT 1"}""", asMember = otherId).andExpect { status { isForbidden() } }
        databaseStatus(otherId).andExpect { status { isForbidden() } }
        logs(otherId).andExpect { status { isForbidden() } }

        databaseStatus(adminId, setOf(PlatformRole.ADMIN)).andExpect { status { isOk() } }
        tables(adminId, "dev", setOf(PlatformRole.ADMIN)).andExpect { status { isOk() } }
        logs(adminId, setOf(PlatformRole.ADMIN)).andExpect { status { isOk() } }
        assertEquals(0, count("SELECT count(*) FROM app_sql_audit"))
    }

    @Test
    fun `제한 계정은 DDL을 못 하고 다른 앱 DB·공개 DB·플랫폼 DB에 접속하지 못한다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        val otherApp = insertApp("sales")
        val otherDev = activeDatabase(otherApp, AppDbEnv.DEV)

        query("dev", """{"sql": "CREATE TABLE t (id int)"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-ADB-05") }
            jsonPath("$.error.fields[0].field") { value("sql") }
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 42501")) }
        }
        // 접속한 앱 DB 밖은 이름으로도 닿지 않습니다.
        query("dev", """{"sql": "SELECT * FROM app_database"}""").andExpect {
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 42P01")) }
        }
        query("dev", """{"sql": "SELECT * FROM ${otherDev.name}.public.items"}""").andExpect {
            jsonPath("$.error.fields[0].reason") { value(containsString("SQLSTATE 0A000")) }
        }

        // 이 앱의 확인용 제한 계정으로 다른 앱 DB·이 앱의 공개 DB·플랫폼 DB·기본 DB에 로그인하면 모두 CONNECT 권한이 없습니다.
        val devRw = { database: String -> dev.copy(name = database) }
        listOf(otherDev.name, prod.name, postgres.databaseName, "postgres").forEach { database ->
            val error = assertFailsWith<SQLException>(database) { appDatabaseService.connect(devRw(database), AppDbAccount.RW).close() }
            assertEquals("42501", error.sqlState, database)
        }
    }

    @Test
    fun `트랜잭션 제어·세션 설정·여러 문장은 DB에 보내지 않고 거절하며 기록은 남긴다`() {
        activeDatabase(projectId, AppDbEnv.DEV)

        listOf("RESET ROLE", "SET ROLE \\\"app-1.dev-admin\\\"", "BEGIN", "SELECT 1; SELECT 2").forEach { sql ->
            query("dev", """{"sql": "$sql"}""").andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-ADB-04") }
            }
        }
        assertEquals(4, count("SELECT count(*) FROM app_sql_audit WHERE sqlstate IS NULL AND duration_ms IS NULL"))

        query("dev", """{"sql": "  "}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
        }
        query("staging", """{"sql": "SELECT 1"}""").andExpect { jsonPath("$.error.fields[0].field") { value("env") } }
    }

    @Test
    fun `공개 DB는 조회는 바로 하고 쓰기는 확인을 거친 뒤에만 실행한다`() {
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        admin(prod) {
            it.createStatement().execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text NOT NULL)")
            it.createStatement().execute("INSERT INTO items (name) VALUES ('a')")
        }

        query("prod", """{"sql": "SELECT count(*) AS n FROM items"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.rows[0][0]") { value("1") }
            jsonPath("$.data.write") { value(false) }
        }
        query("prod", """{"sql": "DELETE FROM items"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-03") }
        }
        assertEquals(1, admin(prod) { rows(it, "SELECT count(*) FROM items") })

        query("prod", """{"sql": "DELETE FROM items", "confirmWrite": true}""").andExpect {
            status { isOk() }
            jsonPath("$.data.rowCount") { value(1) }
            jsonPath("$.data.write") { value(true) }
        }
        assertEquals(0, admin(prod) { rows(it, "SELECT count(*) FROM items") })
        assertEquals(
            listOf("false 00000", "true 25006", "true 00000"),
            jdbcTemplate.queryForList(
                "SELECT is_write || ' ' || sqlstate FROM app_sql_audit WHERE env = 'PROD' ORDER BY app_sql_audit_id",
                String::class.java,
            ),
        )
    }

    @Test
    fun `공개 승인 전환 중에는 공개 DB를 조회만 한다`() {
        val prod = activeDatabase(projectId, AppDbEnv.PROD)
        admin(prod) { it.createStatement().execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text)") }
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, promotion_step, promotion_step_at)
            VALUES (?, ?, 'registry/apps/weather@sha256:a', '변경', 'PROMOTING', 'LOCK_WRITES', CURRENT_TIMESTAMP)
            """.trimIndent(),
            projectId,
            ownerId,
        )

        databaseStatus(ownerId).andExpect { jsonPath("$.data.promoting") { value(true) } }
        query("prod", """{"sql": "SELECT * FROM items"}""").andExpect { status { isOk() } }
        query("prod", """{"sql": "INSERT INTO items (name) VALUES ('a')"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-08") }
        }
        query("prod", """{"sql": "INSERT INTO items (name) VALUES ('a')", "confirmWrite": true}""").andExpect {
            jsonPath("$.error.code") { value("ERR-ADB-08") }
        }
    }

    @Test
    fun `크기 한도 트리거에 막힌 쓰기는 ERR-ADB-02다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        admin(dev) {
            it.createStatement().execute("CREATE TABLE items (id int)")
            it.createStatement().execute(
                "CREATE FUNCTION full_guard() RETURNS trigger LANGUAGE plpgsql AS " +
                    "\$\$ BEGIN RAISE EXCEPTION 'full' USING ERRCODE = 'GS001'; END \$\$",
            )
            it.createStatement().execute(
                "CREATE TRIGGER g AFTER INSERT ON items FOR EACH STATEMENT EXECUTE FUNCTION full_guard()",
            )
        }

        query("dev", """{"sql": "INSERT INTO items VALUES (1)"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-02") }
        }
        assertEquals("GS001", jdbcTemplate.queryForObject("SELECT sqlstate FROM app_sql_audit", String::class.java))
    }

    @Test
    fun `결과는 500행과 셀 1000자에서 자른다`() {
        activeDatabase(projectId, AppDbEnv.DEV)

        query("dev", """{"sql": "SELECT g FROM generate_series(1, 600) g"}""").andExpect {
            jsonPath("$.data.rows.length()") { value(500) }
            jsonPath("$.data.rowCount") { value(500) }
            jsonPath("$.data.truncated") { value(true) }
        }
        query("dev", """{"sql": "SELECT repeat('a', 2000) AS v"}""").andExpect {
            jsonPath("$.data.rows[0][0]") { value("a".repeat(1000)) }
            jsonPath("$.data.truncated") { value(true) }
        }
    }

    @Test
    fun `상태는 환경별 DB 유무·한도·마이그레이션 버전을 주고 스키마는 public의 테이블과 컬럼만 준다`() {
        val dev = activeDatabase(projectId, AppDbEnv.DEV)
        admin(dev) {
            it.createStatement().execute("CREATE TABLE items (id bigserial PRIMARY KEY, name varchar(100) NOT NULL, memo text)")
            it.createStatement().execute("COMMENT ON COLUMN items.name IS '이름'")
            it.createStatement().execute("CREATE VIEW item_names AS SELECT name FROM items")
            it.createStatement().execute(
                "CREATE TABLE flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50), success boolean NOT NULL)",
            )
            it.createStatement().execute("INSERT INTO flyway_schema_history VALUES (1, '1', true), (2, '2', true), (3, '3', false)")
        }

        databaseStatus(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.available") { value(true) }
            jsonPath("$.data.sizeLimitBytes") { value(524288000) }
            jsonPath("$.data.promoting") { value(false) }
            jsonPath("$.data.databases[0].env") { value("DEV") }
            jsonPath("$.data.databases[0].exists") { value(true) }
            jsonPath("$.data.databases[0].migrationVersion") { value("2") }
            jsonPath("$.data.databases[1].env") { value("PROD") }
            jsonPath("$.data.databases[1].exists") { value(false) }
            jsonPath("$.data.databases[0].name") { doesNotExist() }
        }
        tables(ownerId, "DEV").andExpect {
            status { isOk() }
            jsonPath("$.data.tables[*].name") { value(contains("flyway_schema_history", "item_names", "items")) }
            jsonPath("$.data.tables[1].kind") { value("VIEW") }
            jsonPath("$.data.tables[2].columns[0].name") { value("id") }
            jsonPath("$.data.tables[2].columns[0].primaryKey") { value(true) }
            jsonPath("$.data.tables[2].columns[1].type") { value("character varying(100)") }
            jsonPath("$.data.tables[2].columns[1].nullable") { value(false) }
            jsonPath("$.data.tables[2].columns[1].comment") { value("이름") }
        }
        tables(ownerId, "prod").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-06") }
        }
    }

    @Test
    fun `중지된 앱이나 DB가 없는 환경에서는 실행하지 않는다`() {
        query("dev", """{"sql": "SELECT 1"}""").andExpect { jsonPath("$.error.code") { value("ERR-ADB-06") } }
        activeDatabase(projectId, AppDbEnv.DEV)
        jdbcTemplate.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", projectId)
        query("dev", """{"sql": "SELECT 1"}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-ADB-06") }
        }
        assertNull(jdbcTemplate.queryForObject("SELECT max(app_sql_audit_id) FROM app_sql_audit", Long::class.java))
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

    private fun rows(
        connection: Connection,
        sql: String,
    ): Int =
        connection.createStatement().executeQuery(sql).use {
            it.next()
            it.getInt(1)
        }

    private fun query(
        env: String,
        body: String,
        asMember: Long = ownerId,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/database/$env/query") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles))
            // 요청자가 앞에 붙인 값(198.51.100.66)은 믿지 않습니다. 뒤의 두 값은 ALB(사용자 주소)와 Envoy(ALB 주소)가 붙인 것입니다.
            header("X-Forwarded-For", "198.51.100.66, 203.0.113.7, 10.0.0.1")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun databaseStatus(
        memberId: Long,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId/database") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles)) }

    private fun tables(
        memberId: Long,
        env: String,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId/database/$env/tables") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
        }

    private fun logs(
        memberId: Long,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId/database/query-logs?env=dev") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
        }

    /** DB 변경 0010 「운영 계정 SQL」의 로컬판입니다(AppDatabaseIntegrationTest와 같음). */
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
        const val PROVISIONER_PASSWORD = "local-provisioner-password"
    }
}
