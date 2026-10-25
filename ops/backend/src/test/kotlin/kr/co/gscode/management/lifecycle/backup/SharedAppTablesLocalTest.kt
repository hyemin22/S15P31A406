package kr.co.gscode.management.lifecycle.backup

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.SQLException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 임시 클러스터 안에서도 메타데이터 DB와 앱 데이터 DB를 분리해 잘못된 DB 연결을 검출한다. */
@EnabledIfEnvironmentVariable(named = "OPS_BACKUP_TEST_PORT", matches = "[0-9]+")
class SharedAppTablesLocalTest {
    private val port = System.getenv("OPS_BACKUP_TEST_PORT").orEmpty()
    private val metadata by lazy { jdbc("gscode_backup_test") }
    private val appDb by lazy { jdbc("gscode_drop_test") }

    private fun jdbc(
        database: String,
        user: String = "backup_test",
    ): JdbcClient = JdbcClient.create(DriverManagerDataSource("jdbc:postgresql://127.0.0.1:$port/$database", user, ""))

    private fun deleter(
        user: String = "backup_test",
        timeout: Duration = Duration.ofSeconds(5),
    ) = JdbcSharedAppTables(
        SharedBackupTables(metadata),
        BackupProperties(host = "127.0.0.1", port = port.toInt(), database = "gscode_drop_test", username = user, timeout = timeout),
    )

    @BeforeEach
    fun prepare() {
        metadata.sql("DROP DATABASE IF EXISTS gscode_drop_test WITH (FORCE)").update()
        metadata.sql("CREATE DATABASE gscode_drop_test").update()
        listOf(
            "DROP TABLE IF EXISTS app_data_source, data_source",
            "CREATE TABLE data_source(data_source_id bigint, target text, permission text[], key text)",
            "CREATE TABLE app_data_source(app_id bigint, data_source_id bigint, granted_at timestamptz)",
            "INSERT INTO data_source VALUES (1, 'SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE'], 'app_data.orders')",
            "INSERT INTO data_source VALUES (2, 'SHARED_RDBMS', ARRAY['READ'], 'app_data.shared_data')",
            "INSERT INTO data_source VALUES (3, 'ATHENA_TABLE', ARRAY['PRIVATE_APP_TABLE'], 'app_data.athena')",
            "INSERT INTO data_source VALUES (4, 'SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE'], 'app_data.other_app')",
            "INSERT INTO app_data_source VALUES (7, 1, null), (7, 2, now()), (7, 3, now()), (8, 4, null)",
        ).forEach { metadata.sql(it).update() }
        listOf(
            "CREATE SCHEMA app_data",
            "CREATE TABLE app_data.orders(id integer PRIMARY KEY, value text)",
            "INSERT INTO app_data.orders VALUES (1, '앱 데이터')",
            "CREATE TABLE app_data.shared_data(id integer)",
            "CREATE TABLE app_data.athena(id integer)",
            "CREATE TABLE app_data.other_app(id integer)",
        ).forEach { appDb.sql(it).update() }
    }

    private fun addTarget(
        id: Long,
        key: String,
        appId: Long = 7,
    ) {
        metadata
            .sql("INSERT INTO data_source VALUES (:id, 'SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE'], :key)")
            .param("id", id)
            .param("key", key)
            .update()
        metadata
            .sql("INSERT INTO app_data_source VALUES (:appId, :id, null)")
            .param("appId", appId)
            .param("id", id)
            .update()
    }

    private fun exists(name: String): Boolean =
        appDb
            .sql("SELECT to_regclass(:name) IS NOT NULL")
            .param("name", name)
            .query(Boolean::class.java)
            .single()

    @Test
    fun `전용 테이블만 삭제하고 공유 테이블과 다른 앱과 메타데이터를 보존하며 재호출은 성공한다`() {
        deleter().drop(7)
        assertFalse(exists("app_data.orders"))
        listOf("shared_data", "athena", "other_app").forEach { assertTrue(exists("app_data.$it")) }
        assertEquals(4, metadata.sql("SELECT count(*) FROM data_source").query(Int::class.java).single())
        deleter().drop(7)
        deleter().drop(999)
    }

    @Test
    fun `같은 앱의 외래키 연결 테이블은 한꺼번에 삭제한다`() {
        appDb.sql("CREATE TABLE app_data.items(id integer REFERENCES app_data.orders(id))").update()
        addTarget(5, "app_data.items")
        deleter().drop(7)
        assertFalse(exists("app_data.orders"))
        assertFalse(exists("app_data.items"))
    }

    @Test
    fun `외부 의존성이 있으면 앞선 대상까지 모두 보존한다`() {
        appDb.sql("CREATE TABLE app_data.a_free(id integer)").update()
        appDb.sql("CREATE VIEW app_data.orders_view AS SELECT * FROM app_data.orders").update()
        addTarget(5, "app_data.a_free")
        assertFailsWith<SQLException> { deleter().drop(7) }
        assertTrue(exists("app_data.a_free"))
        assertTrue(exists("app_data.orders"))
        assertTrue(exists("app_data.orders_view"))
    }

    @Test
    fun `다른 앱에 읽기 권한으로라도 연결된 같은 물리 테이블은 삭제하지 않는다`() {
        metadata.sql("INSERT INTO data_source VALUES (5, 'SHARED_RDBMS', ARRAY['READ'], 'app_data.orders')").update()
        metadata.sql("INSERT INTO app_data_source VALUES (8, 5, null)").update()
        assertFailsWith<IllegalStateException> { deleter().drop(7) }
        assertTrue(exists("app_data.orders"))
    }

    @Test
    fun `public 생략과 별도 데이터 소스 ID도 같은 테이블로 판정한다`() {
        appDb.sql("CREATE TABLE public.shared_orders(id integer)").update()
        addTarget(5, "public.shared_orders")
        addTarget(6, "shared_orders", appId = 8)
        assertFailsWith<IllegalStateException> { deleter().drop(7) }
        assertTrue(exists("public.shared_orders"))
        assertTrue(exists("app_data.orders"))
    }

    @Test
    fun `앱 파티션과 자식은 삭제하지만 다른 앱이 쓰는 파티션이 있으면 전부 보존한다`() {
        appDb.sql("CREATE TABLE app_data.partitioned(id integer) PARTITION BY RANGE(id)").update()
        appDb.sql("CREATE TABLE app_data.part_1 PARTITION OF app_data.partitioned FOR VALUES FROM (0) TO (10)").update()
        addTarget(5, "app_data.partitioned")
        addTarget(6, "app_data.part_1", appId = 8)
        assertFailsWith<IllegalStateException> { deleter().drop(7) }
        assertTrue(exists("app_data.orders"))
        assertTrue(exists("app_data.part_1"))
        metadata.sql("DELETE FROM app_data_source WHERE data_source_id = 6").update()
        deleter().drop(7)
        assertFalse(exists("app_data.partitioned"))
        assertFalse(exists("app_data.part_1"))
    }

    @Test
    fun `잘못된 식별자는 어떤 테이블도 삭제하기 전에 거절한다`() {
        addTarget(5, "app_data.*")
        assertFailsWith<IllegalArgumentException> { deleter().drop(7) }
        assertTrue(exists("app_data.orders"))
    }

    @Test
    fun `일반 테이블 대신 뷰가 등록되어 있으면 전체 작업을 실패로 처리한다`() {
        appDb.sql("CREATE VIEW app_data.orders_view AS SELECT * FROM app_data.orders").update()
        addTarget(5, "app_data.orders_view")
        assertFailsWith<IllegalStateException> { deleter().drop(7) }
        assertTrue(exists("app_data.orders"))
    }

    @Test
    fun `삭제 권한이 없으면 데이터가 보존되고 연결도 정리된다`() {
        metadata.sql("DROP ROLE IF EXISTS backup_drop_reader").update()
        metadata.sql("CREATE ROLE backup_drop_reader LOGIN").update()
        appDb.sql("GRANT USAGE ON SCHEMA app_data TO backup_drop_reader").update()
        appDb.sql("GRANT SELECT ON ALL TABLES IN SCHEMA app_data TO backup_drop_reader").update()
        assertFailsWith<SQLException> { deleter(user = "backup_drop_reader").drop(7) }
        assertTrue(exists("app_data.orders"))
    }

    @Test
    fun `테이블 잠금을 기다리다 제한 시간이 지나면 실패하고 나중에 다시 삭제할 수 있다`() {
        DriverManagerDataSource("jdbc:postgresql://127.0.0.1:$port/gscode_drop_test", "backup_test", "").connection.use { lock ->
            lock.autoCommit = false
            lock.createStatement().use { it.execute("LOCK TABLE app_data.orders IN ACCESS SHARE MODE") }
            assertFailsWith<SQLException> { deleter(timeout = Duration.ofMillis(300)).drop(7) }
            lock.rollback()
        }
        assertTrue(exists("app_data.orders"))
        deleter().drop(7)
        assertFalse(exists("app_data.orders"))
    }
}
