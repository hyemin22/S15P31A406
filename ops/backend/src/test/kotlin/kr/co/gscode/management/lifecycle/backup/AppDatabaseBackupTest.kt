package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.lifecycle.client.FakeDeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 플랫폼 DB 대상 판정·실제 S3 HTTP 저장·재시도를 검증한다. CLI는 인자와 환경을 기록하는 실행기로 교체한다. */
class AppDatabaseBackupTest : OpsIntegrationTest() {
    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var client: JdbcClient
    private val credentials = mutableMapOf<String, String?>()
    private var appId = 0L

    @BeforeEach
    fun setup() {
        listOf("aws.accessKeyId", "aws.secretAccessKey").forEach {
            credentials[it] = System.getProperty(it)
            System.setProperty(it, "local-test")
        }
        jdbc.execute("TRUNCATE app_database, app, template, member RESTART IDENTITY CASCADE")
        val owner =
            id(
                "INSERT INTO member(name,sso_subject,email,role) VALUES ('담당자','backup-test','backup@example.com','DEVELOPER') RETURNING member_id",
            )
        val template = id("INSERT INTO template(name,repo_url) VALUES ('fullstack','templates/fullstack') RETURNING template_id")
        appId =
            id(
                "INSERT INTO app(name,domain,type,category,status,owner_id,template_id) VALUES ('백업 앱','backup-app','FE_BE','ETC','OPERATING',?,?) RETURNING app_id",
                owner,
                template,
            )
    }

    @AfterEach
    fun restoreCredentials() {
        credentials.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
    }

    @Test
    fun `테이블 목록이 아닌 공개 DB 전체를 관리 계정으로 덤프하고 검증한 파일만 저장한다`() {
        val prod = database("PROD")
        database("DEV")
        BackupS3Server().use { server ->
            val properties = properties(server.endpoint)
            val process = RecordingProcess(properties)
            S3BackupStore(properties).use { store ->
                val service = service(properties, process, store)
                val operation = S3BackupStoreTest.operation().copy(appId = appId)
                val key = service.backup(operation, BackupTarget.APP_DB)
                assertEquals("stopped/$appId/${operation.startedEventId}.dump", key)
                assertEquals("app_${appId}_$prod", process.environments.first().getValue("PGDATABASE"))
                assertEquals("app-$appId.prod-admin", process.environments.first().getValue("PGUSER"))
                assertEquals("gscode-ops-backup", process.environments.first().getValue("PGAPPNAME"))
                val dump = process.commands.first()
                assertTrue("--exclude-schema=gscode_guard" in dump)
                assertTrue("--no-owner" in dump && "--no-acl" in dump)
                assertTrue(dump.none { it.startsWith("--table") || it.contains(process.environments.first().getValue("PGPASSWORD")) })
                assertTrue("--list" in process.commands.last())
                assertEquals(1, server.puts)
                assertTrue(process.files.none { Files.exists(it) })
            }
        }
    }

    @Test
    fun `공개 전 앱은 유일한 테스트 DB를 백업한다`() {
        val dev = database("DEV")
        BackupS3Server().use { server ->
            val properties = properties(server.endpoint)
            val process = RecordingProcess(properties)
            S3BackupStore(properties).use { store ->
                service(properties, process, store).backup(S3BackupStoreTest.operation().copy(appId = appId), BackupTarget.APP_DB)
                assertEquals("app_${appId}_$dev", process.environments.first().getValue("PGDATABASE"))
                assertEquals("app-$appId.dev-admin", process.environments.first().getValue("PGUSER"))
            }
        }
    }

    @Test
    fun `IAM 인증은 주입한 자격 증명으로 RDS 토큰을 서명해 덤프 환경으로만 넘긴다`() {
        database("PROD")
        BackupS3Server().use { server ->
            val properties = properties(server.endpoint, auth = "iam")
            val process = RecordingProcess(properties)
            val credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATESTONLY", "test-secret"))
            S3BackupStore(properties).use { store ->
                service(properties, process, store, credentials).precheck(appId, BackupTarget.APP_DB)
            }
            val environment = process.environments.first()
            val token = environment.getValue("PGPASSWORD")
            assertTrue(token.startsWith("${properties.host}:${properties.port}/?"))
            assertTrue("Action=connect" in token && "X-Amz-Signature=" in token && "AKIATESTONLY" in token)
            assertEquals("require", environment.getValue("PGSSLMODE"))
            assertEquals("app-$appId.prod-admin", environment.getValue("PGUSER"))
            assertEquals("gscode-ops-backup", environment.getValue("PGAPPNAME"))
            assertTrue(process.commands.flatten().none { it.contains("X-Amz-Signature") })
        }
    }

    @Test
    fun `DB 삭제 후 프로세스가 다시 떠도 같은 작업의 백업을 재사용하고 새 덤프를 만들지 않는다`() {
        database("PROD")
        BackupS3Server().use { server ->
            val properties = properties(server.endpoint)
            val process = RecordingProcess(properties)
            val operation = S3BackupStoreTest.operation().copy(appId = appId)
            val key = S3BackupStore(properties).use { service(properties, process, it).backup(operation, BackupTarget.APP_DB) }
            jdbc.update("UPDATE app_database SET status = 'DROPPED', dropped_at = now() WHERE app_id = ?", appId)
            S3BackupStore(properties).use { store ->
                val restarted = service(properties, process, store)
                assertEquals(key, restarted.findBackup(operation))
                assertEquals(key, restarted.backup(operation, BackupTarget.APP_DB))
            }
            assertEquals(1, server.puts)
            assertEquals(2, process.commands.size)
        }
    }

    @Test
    fun `덤프 검증 실패나 원본 없음은 백업 성공으로 처리하지 않는다`() {
        database("PROD")
        BackupS3Server().use { server ->
            val properties = properties(server.endpoint)
            val process = RecordingProcess(properties).apply { verificationFails = true }
            S3BackupStore(properties).use { store ->
                val service = service(properties, process, store)
                assertFailsWith<IllegalStateException> {
                    service.backup(
                        S3BackupStoreTest.operation().copy(appId = appId),
                        BackupTarget.APP_DB,
                    )
                }
                assertTrue(server.objects.isEmpty())
                assertTrue(process.files.none { Files.exists(it) })
                jdbc.update("UPDATE app_database SET status = 'DROPPED', dropped_at = now() WHERE app_id = ?", appId)
                assertFailsWith<IllegalStateException> { service.precheck(appId, BackupTarget.APP_DB) }
                assertTrue(server.objects.isEmpty())
            }
        }
    }

    private fun service(
        properties: BackupProperties,
        process: PgBackupProcess,
        store: S3BackupStore,
        credentials: AwsCredentialsProvider = StaticCredentialsProvider.create(AwsBasicCredentials.create("unused", "unused")),
    ) = AppDatabaseBackup(
        client,
        properties,
        store,
        FakeDeploymentRuntimeClient(),
        SharedBackupTables(client),
        PostgresTableDump(properties, process),
        credentials,
    )

    private fun properties(
        endpoint: String,
        auth: String = "password",
    ) = BackupProperties(
        mode = "app-db",
        auth = auth,
        localPasswordKey = "test-local-password-key",
        bucket = "backups",
        endpoint = endpoint,
    )

    private fun database(env: String): Long =
        id("INSERT INTO app_database(app_id,env,status) VALUES (?,?::app_env,'ACTIVE') RETURNING app_database_id", appId, env)

    private fun id(
        sql: String,
        vararg values: Any,
    ): Long = checkNotNull(jdbc.queryForObject(sql, Long::class.java, *values))

    private class RecordingProcess(
        properties: BackupProperties,
    ) : PgBackupProcess(properties) {
        val commands = mutableListOf<List<String>>()
        val environments = mutableListOf<Map<String, String>>()
        val files = mutableListOf<Path>()
        var verificationFails = false

        override fun execute(
            command: List<String>,
            environment: Map<String, String>,
        ) {
            commands += command
            environments += environment
            command.firstOrNull { it.startsWith("--file=") }?.let {
                val file = Path.of(it.removePrefix("--file="))
                files.add(file)
                Files.writeString(file, "test archive")
            }
            if ("--list" in command && verificationFails) error("검증 실패")
        }
    }
}
