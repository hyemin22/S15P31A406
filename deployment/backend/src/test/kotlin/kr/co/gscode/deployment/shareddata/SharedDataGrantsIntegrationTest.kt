package kr.co.gscode.deployment.shareddata

import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbConfiguration
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.AppDbWorkloadAccess
import kr.co.gscode.deployment.appdb.SharedDataGrants
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.sql.Connection
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 공용 데이터 DB 권한([SharedDataGrants], ADR 0041)을 실제 PostgreSQL 16에서 봅니다. 로컬 E2E처럼 비밀번호 경로이고,
 * 앱 역할로 직접 접속해 받은 테이블만 읽고 쓰기는 못 하는지, 확인용 계정은 접속하지 못하는지 확인합니다.
 */
@IntegrationTest
class SharedDataGrantsIntegrationTest(
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private lateinit var service: AppDatabaseService
    private lateinit var grants: SharedDataGrants
    private lateinit var runtime: AppDatabaseService.Runtime
    private val appId = NEXT_APP_ID.incrementAndGet()

    @BeforeEach
    fun setUp() {
        SharedDataTestDatabase.ensure(jdbcTemplate, postgres)
        val properties =
            AppDbProperties(
                enabled = true,
                auth = AppDbAuth.PASSWORD,
                host = postgres.host,
                port = postgres.getMappedPort(5432),
                provisionerPassword = SharedDataTestDatabase.PROVISIONER_PASSWORD,
                localPasswordKey = "test-local-password-key",
                sharedDataDatabase = SharedDataTestDatabase.DATABASE,
            )
        val repository = AppDatabaseRepository(jdbcTemplate)
        val transactions = TransactionTemplate(transactionManager)
        runtime =
            AppDbConfiguration.runtime(
                properties,
                repository,
                jdbcTemplate,
                transactions,
                JsonMapper.builder().build(),
                freeStorage = { null },
                workloadAccess = AppDbWorkloadAccess.None,
            )
        service = AppDatabaseService(repository, transactions, runtime)
        grants = checkNotNull(service.sharedData)
    }

    @AfterEach
    fun cleanUp() {
        runCatching { service.deleteApp(appId) }
    }

    @Test
    fun `공개 제한 계정은 받은 테이블만 읽고, 쓰기와 다른 테이블은 막히며 확인용 계정은 접속하지 못한다`() {
        service.prepareApp(appId)
        grants.sync(appId, setOf("station_sales"))

        connect(AppDbEnv.PROD).use { connection ->
            assertEquals(1, connection.count("SELECT count(*) FROM station_sales"))
            assertSqlState("42501") { connection.execute("INSERT INTO station_sales (station, amount) VALUES ('새 주유소', 1)") }
            assertSqlState("42501") { connection.count("SELECT count(*) FROM fuel_price") }
        }
        assertSqlState("42501") { connect(AppDbEnv.DEV).close() }
        assertTrue(appId in grants.grantedAppIds())
    }

    @Test
    fun `읽을 테이블을 늘리고 줄이며, 다시 불러도 같고 쓰기는 늘 막힌다`() {
        service.prepareApp(appId)
        grants.sync(appId, setOf("station_sales", "fuel_price"))
        connect(AppDbEnv.PROD).use { assertEquals(1, it.count("SELECT count(*) FROM fuel_price")) }

        assertTrue(grants.sync(appId, setOf("station_sales")) > 0)
        assertEquals(0, grants.sync(appId, setOf("station_sales")), "다시 불러도 바꿀 것이 없습니다.")
        connect(AppDbEnv.PROD).use { connection ->
            assertEquals(1, connection.count("SELECT count(*) FROM station_sales"))
            assertSqlState("42501") { connection.execute("UPDATE station_sales SET amount = 0") }
            assertSqlState("42501") { connection.execute("DELETE FROM station_sales") }
            assertSqlState("42501") { connection.count("SELECT count(*) FROM fuel_price") }
        }
    }

    @Test
    fun `모두 거두면 공용 데이터 DB에 접속하지 못하고, 역할을 지울 수 있다`() {
        service.prepareApp(appId)
        grants.sync(appId, setOf("station_sales"))

        grants.revokeAll(appId)

        assertSqlState("42501") { connect(AppDbEnv.PROD).close() }
        assertFalse(appId in grants.grantedAppIds())

        // 권한이 남은 채로 폐기해도 deleteApp이 먼저 거두므로 역할이 지워집니다.
        grants.sync(appId, setOf("station_sales"))
        service.deleteApp(appId)
        assertEquals(0, roleCount(SharedDataGrants.role(appId)))
    }

    @Test
    fun `없는 테이블은 건너뛰고, 역할이 없으면 줄 권한이 있을 때만 실패한다`() {
        assertEquals(0, grants.sync(appId, emptySet()))
        assertFailsWith<IllegalStateException> { grants.sync(appId, setOf("station_sales")) }

        service.prepareApp(appId)
        grants.sync(appId, setOf("missing_table"))
        assertSqlState("42501") { connect(AppDbEnv.PROD).close() }

        assertTrue(grants.tableExists("station_sales"))
        assertFalse(grants.tableExists("missing_table"))
        assertFalse(grants.tableExists("Station_Sales"), "이름은 대소문자를 그대로 봅니다.")
    }

    @Test
    fun `개발용 샘플 DB 권한은 확인용 계정에만 주고, 공개 계정 권한과 따로 세며 열·행을 읽어 내보낸다`() {
        // 테스트에서는 같은 DB를 샘플 DB로도 씁니다. 계정(env)만 다릅니다(ADR 0054).
        val samples = SharedDataGrants(runtime.connector, "gscode_app_provisioner", SharedDataTestDatabase.DATABASE, AppDbEnv.DEV)
        service.prepareApp(appId)

        samples.sync(appId, setOf("station_sales"))

        connect(AppDbEnv.DEV).use { connection ->
            assertEquals(1, connection.count("SELECT count(*) FROM station_sales"))
            assertSqlState("42501") { connection.execute("INSERT INTO station_sales (station, amount) VALUES ('새 주유소', 1)") }
            assertSqlState("42501") { connection.count("SELECT count(*) FROM fuel_price") }
        }
        assertSqlState("42501") { connect(AppDbEnv.PROD).close() }
        assertTrue(appId in samples.grantedAppIds())
        assertFalse(appId in grants.grantedAppIds(), "샘플 권한은 공개 계정 권한으로 세지 않습니다.")

        assertEquals(listOf("id" to "bigint", "station" to "text", "amount" to "integer"), samples.columns("station_sales"))
        assertEquals(null, samples.columns("missing_table"))
        val rows = mutableListOf<List<String?>>()
        assertTrue(samples.readRows("station_sales", 10) { rows += it })
        assertEquals<List<List<String?>>>(listOf(listOf("1", "예시 주유소", "100")), rows)
        assertFalse(samples.readRows("missing_table", 10) { rows += it })

        // 폐기하면 deleteApp이 샘플 DB 권한도 거두고 역할을 지웁니다.
        val withSamples =
            AppDatabaseService(AppDatabaseRepository(jdbcTemplate), TransactionTemplate(transactionManager), runtimeWith(samples))
        withSamples.deleteApp(appId)
        assertFalse(appId in samples.grantedAppIds())
        assertEquals(0, roleCount(AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.RW)))
    }

    private fun runtimeWith(samples: SharedDataGrants) =
        AppDatabaseService.Runtime(
            runtime.capacity,
            runtime.provisioner,
            runtime.connector,
            runtime.tools,
            runtime.backups,
            runtime.workloadAccess,
            runtime.sharedData,
            samples,
        )

    private fun connect(env: AppDbEnv): Connection =
        runtime.connector
            .endpoint(SharedDataTestDatabase.DATABASE, AppDbNames.role(appId, env, AppDbAccount.RW))
            .connect()

    private fun superuser(block: (Connection) -> Unit) = SharedDataTestDatabase.connect(postgres).use(block)

    private fun roleCount(role: String): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname = ?", Int::class.java, role))

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.count(sql: String): Int =
        createStatement().use { s ->
            s.executeQuery(sql).use {
                it.next()
                it.getInt(1)
            }
        }

    private fun assertSqlState(
        state: String,
        block: () -> Unit,
    ) {
        val error = assertFailsWith<SQLException> { block() }
        assertEquals(state, error.sqlState, error.message)
    }

    private companion object {
        /** 역할 이름은 서버 전체에서 하나이므로 다른 테스트의 앱 ID와 겹치지 않게 큰 수를 씁니다. */
        val NEXT_APP_ID = AtomicLong(940_000L + (System.nanoTime() % 10_000))
    }
}
