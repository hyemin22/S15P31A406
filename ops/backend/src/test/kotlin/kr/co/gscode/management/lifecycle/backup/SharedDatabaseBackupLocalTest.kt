package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.BackupTarget
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** tools/test-shared-db-backup.sh가 임시 PostgreSQL 16을 띄워 실행한다. 운영 DB 접속 환경변수는 사용하지 않는다. */
@EnabledIfEnvironmentVariable(named = "OPS_BACKUP_TEST_PORT", matches = "[0-9]+")
class SharedDatabaseBackupLocalTest {
    @TempDir
    lateinit var directory: Path
    private val port = System.getenv("OPS_BACKUP_TEST_PORT").orEmpty()
    private val pgBin = System.getenv("OPS_BACKUP_TEST_PG_BIN").orEmpty()
    private val jdbc by lazy {
        JdbcClient.create(DriverManagerDataSource("jdbc:postgresql://127.0.0.1:$port/gscode_backup_test", "backup_test", ""))
    }
    private val oldCredentials = mutableMapOf<String, String?>()

    @BeforeEach
    fun prepare() {
        for (name in listOf("aws.accessKeyId", "aws.secretAccessKey")) {
            oldCredentials[name] = System.getProperty(name)
            System.setProperty(name, "local-test")
        }
        listOf(
            "DROP SCHEMA IF EXISTS backup_test_data CASCADE",
            "CREATE SCHEMA backup_test_data",
            "DROP TABLE IF EXISTS app_data_source, data_source",
            "CREATE TABLE data_source(data_source_id bigint, target text, permission text[], key text)",
            "CREATE TABLE app_data_source(app_id bigint, data_source_id bigint, granted_at timestamptz)",
            "CREATE TABLE backup_test_data.orders(id integer PRIMARY KEY, value text)",
            "INSERT INTO backup_test_data.orders VALUES (1, '테스트 주문'), (2, '둘째 주문')",
            "CREATE TABLE backup_test_data.unrelated(id integer)",
            "INSERT INTO data_source VALUES (1, 'SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE'], 'backup_test_data.orders')",
            "INSERT INTO data_source VALUES (2, 'SHARED_RDBMS', ARRAY['READ'], 'backup_test_data.unrelated')",
            "INSERT INTO data_source VALUES (3, 'ATHENA_TABLE', ARRAY['PRIVATE_APP_TABLE'], 'excluded_athena')",
            "INSERT INTO data_source VALUES (4, 'SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE'], 'other_app')",
            "INSERT INTO app_data_source VALUES (7, 1, null), (7, 2, now()), (7, 3, now()), (8, 4, now())",
        ).forEach { jdbc.sql(it).update() }
    }

    @AfterEach
    fun cleanup() {
        oldCredentials.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
    }

    private fun properties(endpoint: String) =
        BackupProperties(
            mode = "shared-db",
            host = "127.0.0.1",
            port = port.toInt(),
            database = "gscode_backup_test",
            username = "backup_test",
            pgDump = "$pgBin/pg_dump",
            pgRestore = "$pgBin/pg_restore",
            bucket = "backups",
            endpoint = endpoint,
        )

    @Test
    fun `앱 전용 테이블만 실제 덤프하고 S3로 전송한 파일에서 데이터를 복원한다`() {
        BackupS3Server().use { server ->
            val props = properties(server.endpoint)
            S3BackupStore(props).use { store ->
                val tables = SharedBackupTables(jdbc)
                assertEquals(listOf(BackupTable("backup_test_data", "orders")), tables.find(7))
                val service = SharedDatabaseAppBackup(tables, PostgresTableDump(props), store)
                service.precheck(7, BackupTarget.SHARED_DB_TABLES)
                // 사전 점검 객체는 지우지 않고(삭제 권한 없음) 버킷 수명 주기가 지운다.
                assertTrue(server.objects.keys.all { it.startsWith(S3BackupStore.CHECK_PREFIX) })
                assertEquals(0, server.deletes)
                val key = service.backup(S3BackupStoreTest.operation(), BackupTarget.SHARED_DB_TABLES)
                val file = Files.write(directory.resolve("download.dump"), server.objects.getValue(key).bytes)
                val list = runRestore(listOf("--list", file.toString()))
                assertTrue(list.contains("TABLE DATA backup_test_data orders"))
                assertFalse(list.contains("unrelated"))
                jdbc.sql("DROP TABLE backup_test_data.orders").update()
                runRestore(listOf("--no-owner", "--no-acl", "--exit-on-error", "--dbname=gscode_backup_test", file.toString()))
                assertEquals(2, jdbc.sql("SELECT count(*) FROM backup_test_data.orders").query(Int::class.java).single())
                assertEquals(
                    "테스트 주문",
                    jdbc.sql("SELECT value FROM backup_test_data.orders WHERE id = 1").query(String::class.java).single(),
                )
            }
        }
    }

    @Test
    fun `비활성화 때 지운 테이블을 백업으로 되살리고, 다시 되살려도 같은 데이터다`() {
        BackupS3Server().use { server ->
            val props = properties(server.endpoint)
            S3BackupStore(props).use { store ->
                val service = SharedDatabaseAppBackup(SharedBackupTables(jdbc), PostgresTableDump(props), store)
                val key = service.backup(S3BackupStoreTest.operation(), BackupTarget.SHARED_DB_TABLES)
                jdbc.sql("DROP TABLE backup_test_data.orders").update()

                service.precheckRestore(7, key, BackupTarget.SHARED_DB_TABLES)
                service.restore(7, key, BackupTarget.SHARED_DB_TABLES)
                service.restore(7, key, BackupTarget.SHARED_DB_TABLES)

                assertEquals(2, jdbc.sql("SELECT count(*) FROM backup_test_data.orders").query(Int::class.java).single())
                assertFailsWith<IllegalStateException> {
                    service.precheckRestore(
                        7,
                        "backup/7/missing.dump",
                        BackupTarget.SHARED_DB_TABLES,
                    )
                }
            }
        }
    }

    @Test
    fun `프로세스 재시작 후 테이블에 접근할 수 없어도 이미 저장한 백업을 재사용한다`() {
        BackupS3Server().use { server ->
            val props = properties(server.endpoint)
            val operation = S3BackupStoreTest.operation()
            val first =
                S3BackupStore(props).use { store ->
                    SharedDatabaseAppBackup(SharedBackupTables(jdbc), PostgresTableDump(props), store)
                        .backup(operation, BackupTarget.SHARED_DB_TABLES)
                }
            jdbc.sql("DROP TABLE backup_test_data.orders").update()
            S3BackupStore(props).use { store ->
                val service = SharedDatabaseAppBackup(SharedBackupTables(jdbc), PostgresTableDump(props), store)
                assertEquals(first, service.findBackup(operation))
                assertEquals(first, service.backup(operation, BackupTarget.SHARED_DB_TABLES))
                assertEquals(1, server.puts)
            }
        }
    }

    @Test
    fun `누락 테이블이나 대상 없음은 백업 성공으로 처리하지 않고 POD DB도 명시적으로 거절한다`() {
        BackupS3Server().use { server ->
            val props = properties(server.endpoint)
            S3BackupStore(props).use { store ->
                val service = SharedDatabaseAppBackup(SharedBackupTables(jdbc), PostgresTableDump(props), store)
                jdbc.sql("UPDATE data_source SET key = 'backup_test_data.missing' WHERE data_source_id = 1").update()
                assertFailsWith<IllegalStateException> { service.precheck(7, BackupTarget.SHARED_DB_TABLES) }
                assertFailsWith<IllegalStateException> { service.backup(S3BackupStoreTest.operation(), BackupTarget.SHARED_DB_TABLES) }
                assertFailsWith<IllegalArgumentException> { service.precheck(123, BackupTarget.SHARED_DB_TABLES) }
                assertFailsWith<IllegalArgumentException> { service.precheck(7, BackupTarget.POD_DB) }
                assertFailsWith<IllegalArgumentException> { service.precheck(7, BackupTarget.APP_DB) }
                assertTrue(server.objects.isEmpty())
            }
        }
    }

    @Test
    fun `검증이나 저장이 실패해도 임시 덤프를 남기지 않는다`() {
        val props = properties("http://127.0.0.1:1")
        val dump = PostgresTableDump(props)
        var temp: Path? = null
        assertFailsWith<IllegalStateException> {
            dump.withDump(listOf(BackupTable("backup_test_data", "orders"))) { file ->
                temp = file
                error("업로드 실패")
            }
        }
        assertFalse(Files.exists(assertNotNull(temp)))
        val broken =
            BackupProperties(
                database = props.database,
                username = props.username,
                port = props.port,
                pgDump = props.pgDump,
                pgRestore = props.pgDump,
            )
        assertFailsWith<IllegalStateException> {
            PostgresTableDump(broken).withDump(listOf(BackupTable("backup_test_data", "orders"))) { error("검증 전에는 업로드 불가") }
        }
    }

    @Test
    fun `선택한 파티션 테이블의 자식 데이터도 백업한다`() {
        jdbc.sql("CREATE TABLE backup_test_data.partitioned(id integer) PARTITION BY RANGE(id)").update()
        jdbc.sql("CREATE TABLE backup_test_data.partition_1 PARTITION OF backup_test_data.partitioned FOR VALUES FROM (0) TO (10)").update()
        jdbc.sql("INSERT INTO backup_test_data.partitioned VALUES (3)").update()
        PostgresTableDump(properties("http://127.0.0.1:1")).withDump(listOf(BackupTable("backup_test_data", "partitioned"))) { file ->
            val listing = runRestore(listOf("--list", file.toString()))
            assertTrue(listing.contains("TABLE DATA backup_test_data partition_1"))
            jdbc.sql("DROP TABLE backup_test_data.partitioned CASCADE").update()
            runRestore(listOf("--no-owner", "--no-acl", "--exit-on-error", "--dbname=gscode_backup_test", file.toString()))
            assertEquals(3, jdbc.sql("SELECT id FROM backup_test_data.partitioned").query(Int::class.java).single())
        }
    }

    private fun runRestore(args: List<String>): String {
        val output = directory.resolve("restore.txt")
        val process =
            ProcessBuilder(listOf("$pgBin/pg_restore") + args)
                .apply {
                    environment().putAll(mapOf("PGHOST" to "127.0.0.1", "PGPORT" to port, "PGUSER" to "backup_test", "PGPASSWORD" to ""))
                    redirectErrorStream(true)
                    redirectOutput(output.toFile())
                }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue(), Files.readString(output))
        return Files.readString(output)
    }
}
