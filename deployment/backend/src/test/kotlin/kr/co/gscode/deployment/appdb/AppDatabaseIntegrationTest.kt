package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.guard.SizeGuard
import kr.co.gscode.deployment.appdb.guard.runSizeGuard
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.unit.DataSize
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 앱 DB 제공 모듈을 실제 PostgreSQL 16(테스트 컨테이너, 플랫폼 DB와 같은 서버)에서 검증합니다. 로컬 E2E처럼 비밀번호 경로(PASSWORD)이고,
 * DB 제공 계정은 DB 변경 0010 「운영 계정 SQL」의 로컬판(비밀번호 로그인, rds_iam 없음)으로 만듭니다.
 *
 * 복제·백업 테스트는 PostgreSQL 16 `pg_dump`·`pg_restore`가 필요합니다. PATH나 `APP_DB_TEST_PG_BIN`에 없으면 건너뛰고,
 * CI의 `deployment-app-db-tests` 잡은 `APP_DB_TEST_REQUIRE_PG_TOOLS=true`로 건너뛰지 않게 합니다.
 */
@IntegrationTest
class AppDatabaseIntegrationTest(
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private val jsonMapper = JsonMapper.builder().build()
    private val access = RecordingWorkloadAccess()
    private val backups = MemoryBackupStore()
    private var freeBytes: () -> Long? = { null }
    private var templateId = 0L
    private var ownerId = 0L

    @Test
    fun `이전 공개 DB 백업 실패 중에는 중단 삭제가 원본을 보존하고 다음 시도가 백업을 끝낸다`() {
        requirePgTools()
        val service = service()
        val app = insertApp()
        service.prepareApp(app)
        val original = service.reserve(app, AppDbEnv.PROD)
        service.build(original.id)
        service.activate(original.id)
        val next = service.reserve(app, AppDbEnv.PROD)
        service.build(next.id)
        service.activate(next.id)
        backups.failWrites = true
        assertFailsWith<IllegalStateException> { service.deleteApp(app, preserveRetired = true) }
        assertTrue(runtime().provisioner.databaseExists(original.name))
        assertTrue(runtime().provisioner.databaseExists(next.name))
        assertEquals(AppDatabaseStatus.RETIRED, repository().get(original.id).status)
        backups.failWrites = false
        service.deleteApp(app, preserveRetired = true)
        assertNotNull(repository().get(original.id).backupKey)
        assertFalse(runtime().provisioner.databaseExists(original.name))
    }

    @Test
    fun `중단 백업은 원래 공개와 확인용 DB 이름 및 제한 계정 권한으로 복구하고 재시도해도 덮어쓰지 않는다`() {
        requirePgTools()
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val dev = service.createTestDatabase(appId, "$appId-stopped")
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items(id int PRIMARY KEY)")
            it.execute("INSERT INTO items VALUES (1)")
        }
        service.activate(dev.id)
        val prod = service.reserve(appId, AppDbEnv.PROD)
        service.build(prod.id, dev.id)
        service.activate(prod.id)
        connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use { it.execute("INSERT INTO items VALUES (2)") }
        service.quiesce(appId)
        val key = "stopped/$appId/999.dump"
        val file = Files.createTempFile("stopped-roundtrip-", ".dump")
        try {
            runtime().tools.dump(runtime().connector.endpoint(prod.name, AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.ADMIN)), file)
            runtime().tools.verify(file)
            backups.put(key, file)
        } finally {
            Files.deleteIfExists(file)
        }
        service.deleteApp(appId)
        service.restoreStopped(appId, listOf(prod.name, dev.name), key)
        assertEquals(AppDatabaseStatus.ACTIVE, repository().get(prod.id).status)
        assertEquals(AppDatabaseStatus.ACTIVE, repository().get(dev.id).status)
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.RW).use { assertEquals(2, it.count("SELECT count(*) FROM items")) }
        connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use {
            assertEquals(2, it.count("SELECT count(*) FROM items"))
            it.execute("INSERT INTO items VALUES (3)")
        }
        service.restoreStopped(appId, listOf(prod.name, dev.name), key)
        connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use { assertEquals(3, it.count("SELECT count(*) FROM items")) }
        assertTrue(backups.objects.containsKey(key)) // 백업 삭제는 운영 관리의 성공 커밋 뒤 별도 정리기가 한다.
    }

    @Test
    fun `공개 DB가 없는 중지된 앱의 테스트 DB는 중단 백업으로 만든다`() {
        requirePgTools()
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val dev = service.createTestDatabase(appId, "$appId-before-stop")
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items(id int PRIMARY KEY)")
            it.execute("INSERT INTO items VALUES (1), (2)")
        }
        service.activate(dev.id)
        val key = "stopped/$appId/998.dump"
        val file = Files.createTempFile("stopped-dev-only-", ".dump")
        try {
            runtime().tools.dump(runtime().connector.endpoint(dev.name, AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.ADMIN)), file)
            backups.put(key, file)
        } finally {
            Files.deleteIfExists(file)
        }
        service.deleteApp(appId)
        service.prepareApp(appId)

        assertFailsWith<IllegalArgumentException> { service.createTestDatabase(appId, "$appId-other", "stopped/${appId + 1}/1.dump") }
        val restored = service.createTestDatabase(appId, "$appId-after-stop", key)
        assertEquals(AppDatabaseStatus.CREATING, repository().get(restored.id).status)
        connect(restored.name, appId, AppDbEnv.DEV, AppDbAccount.RW).use { assertEquals(2, it.count("SELECT count(*) FROM items")) }
    }

    @Test
    fun `중단 DB 재예약도 용량 한도를 검사하고 실패하면 DROPPED 상태를 유지한다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val target = service.createTestDatabase(appId, "$appId-restore-full")
        service.activate(target.id)
        service.deleteApp(appId)
        val limited = service(appShare = DataSize.ofMegabytes(500))
        val other = insertApp()
        limited.prepareApp(other)
        limited.createTestDatabase(other, "$other-occupy")
        val failure = assertFailsWith<BusinessException> { limited.restoreStopped(appId, listOf(target.name), "stopped/$appId/999.dump") }
        assertEquals(ErrorCode.APP_DB_SPACE_EXHAUSTED, failure.errorCode)
        assertEquals(AppDatabaseStatus.DROPPED, repository().get(target.id).status)
        assertFalse(runtime().provisioner.databaseExists(target.name))
    }

    @Test
    fun `중단 백업 전 앱 연결을 끊고 늦게 열린 관리자 연결의 쓰기도 차단한다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val database = service.createTestDatabase(appId, "$appId-stop")
        connect(database.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items(id int)")
            it.execute("INSERT INTO items VALUES (1)")
        }
        service.activate(database.id)
        service.quiesce(appId)
        assertSqlState("42501") { connect(database.name, appId, AppDbEnv.DEV, AppDbAccount.RW).close() }
        connect(database.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            assertEquals(1, it.count("SELECT count(*) FROM items"))
            assertSqlState("25006") { it.execute("INSERT INTO items VALUES (2)") }
        }
        service.deleteApp(appId)
        assertEquals(AppDatabaseStatus.DROPPED, repository().get(database.id).status)
    }

    @BeforeEach
    fun setUp() {
        ensureProvisioner()
        val suffix = UUID.randomUUID().toString().take(8)
        ownerId =
            id(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-$suffix', 'EMP-$suffix', '$suffix@example.com', 'DEVELOPER') RETURNING member_id",
            )
        templateId = id("INSERT INTO template (name, repo_url) VALUES ('fullstack-$suffix', 'templates/fullstack') RETURNING template_id")
    }

    @AfterEach
    fun cleanUp() {
        jdbcTemplate.queryForList("SELECT DISTINCT app_id FROM app_database", Long::class.java).filterNotNull().forEach { appId ->
            runCatching { service().deleteApp(appId) }
        }
        listOf("app_database", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `앱 DB를 만들면 환경별 계정만 접속하고 제한 계정은 DML만 한다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val dev = service.createTestDatabase(appId, "$appId-a")

        assertEquals(AppDatabaseStatus.CREATING, dev.status)
        assertEquals("app_${appId}_${dev.id}", dev.name)
        assertEquals(listOf(appId), access.granted)
        // 관리 계정이 마이그레이션으로 만든 객체는 기본 권한으로 제한 계정·쓰기 묶음에 열립니다.
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text NOT NULL)")
        }
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.RW).use { rw ->
            rw.execute("INSERT INTO items (name) VALUES ('a')")
            rw.execute("UPDATE items SET name = 'b'")
            assertEquals(1, rw.count("SELECT count(*) FROM items"))
            assertSqlState("42501") { rw.execute("CREATE TABLE other (id int)") }
            assertSqlState("42501") { rw.execute("TRUNCATE items") }
            assertSqlState("42501") { rw.execute("CREATE TEMP TABLE scratch (id int)") }
            assertSqlState("42501") { rw.execute("ALTER TABLE items ADD COLUMN x int") }
        }
        // 확인용 계정은 공개 계정과 다르고, 플랫폼 DB에는 아무 앱 계정도 접속하지 못합니다.
        assertSqlState("42501") { connect(dev.name, appId, AppDbEnv.PROD, AppDbAccount.ADMIN).close() }
        assertSqlState("42501") { connect(postgres.databaseName, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).close() }
        // 앱 계정은 크기 확인 함수를 바꿀 수 없습니다.
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use { admin ->
            assertSqlState(
                "42501",
            ) { admin.execute("CREATE OR REPLACE FUNCTION ${SizeGuard.FUNCTION} RETURNS trigger LANGUAGE sql AS 'SELECT NULL'") }
            assertSqlState("42501") { admin.execute("DROP SCHEMA ${SizeGuard.SCHEMA} CASCADE") }
        }
    }

    @Test
    fun `역할에 연결 한도와 문장 시간·임시 파일·느린 쿼리 설정을 건다`() {
        val appId = insertApp()
        service().prepareApp(appId)
        service().prepareApp(appId)

        assertEquals(5, connLimit(AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.RW)))
        assertEquals(3, connLimit(AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.RW)))
        assertEquals(4, connLimit(AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.ADMIN)))
        assertEquals(
            setOf("statement_timeout=30s", "temp_file_limit=256MB", "log_min_duration_statement=1s"),
            roleSettings(AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.RW)),
        )
        assertEquals(
            setOf("temp_file_limit=512MB", "log_min_duration_statement=1s"),
            roleSettings(AppDbNames.role(appId, AppDbEnv.PROD, AppDbAccount.ADMIN)),
        )
        assertFalse(
            jdbcTemplate.queryForObject(
                "SELECT rolcanlogin FROM pg_roles WHERE rolname = ?",
                Boolean::class.java,
                AppDbNames.writeRole(appId, AppDbEnv.PROD),
            )!!,
        )
    }

    @Test
    fun `크기 확인 트리거는 한도를 넘은 쓰기를 GS001로 막고 조회·삭제는 받는다`() {
        // 한도 1바이트: 어떤 쓰기든 문장이 끝난 뒤 한도를 넘습니다.
        val service = service(perDatabase = DataSize.ofBytes(1))
        val appId = insertApp()
        service.prepareApp(appId)
        val dev = service.createTestDatabase(appId, "$appId-a")
        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text)")
            it.execute("CREATE TABLE logs (id int) PARTITION BY RANGE (id)")
            it.execute("CREATE TABLE logs_1 PARTITION OF logs FOR VALUES FROM (0) TO (100)")
        }

        // 마이그레이션 Job의 size-guard 컨테이너와 같은 환경 변수로 실행합니다.
        val output = mutableListOf<String>()
        val exit =
            runSizeGuard(
                mapOf(
                    "PGHOST" to postgres.host,
                    "PGPORT" to postgres.getMappedPort(5432).toString(),
                    "PGDATABASE" to dev.name,
                    "PGUSER" to AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.ADMIN),
                    "PGPASSWORD" to credentials().password(AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.ADMIN)),
                    "GSCODE_DB_AUTH" to "password",
                ),
            ) { output += it }
        assertEquals(0, exit, output.joinToString())
        assertTrue(output.single().contains("3개"))

        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.RW).use { rw ->
            assertSqlState(SizeGuard.SIZE_LIMIT_SQLSTATE) { rw.execute("INSERT INTO items (name) VALUES ('a')") }
            assertSqlState(SizeGuard.SIZE_LIMIT_SQLSTATE) { rw.execute("INSERT INTO logs_1 VALUES (1)") }
            assertEquals(0, rw.count("SELECT count(*) FROM items"))
            rw.execute("DELETE FROM items")
        }
        // 다시 붙여도 같습니다(CREATE OR REPLACE).
        assertEquals(0, runSizeGuard(guardEnv(dev, appId)) { })
    }

    @Test
    fun `size-guard는 설정이 없거나 틀리면 종료 코드 1이다`() {
        val output = mutableListOf<String>()
        assertEquals(1, runSizeGuard(mapOf("PGHOST" to "localhost")) { output += it })
        assertTrue(output.single().contains("PGDATABASE"))
        assertEquals(1, runSizeGuard(mapOf("PGHOST" to "h", "PGDATABASE" to "d", "PGUSER" to "u", "GSCODE_DB_AUTH" to "x")) { })
    }

    @Test
    fun `쓰기 잠금은 읽기를 두고 쓰기를 42501로 막으며 쓰던 트랜잭션은 기다린 뒤 끊는다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val prod = service.reserve(appId, AppDbEnv.PROD)
        service.build(prod.id)
        service.activate(prod.id)
        connect(
            prod.name,
            appId,
            AppDbEnv.PROD,
            AppDbAccount.ADMIN,
        ).use { it.execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text)") }

        val reader = connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW)
        val writer = connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW)
        writer.autoCommit = false
        writer.execute("INSERT INTO items (name) VALUES ('in-flight')")

        assertEquals(1, service.lockWrites(appId))

        reader.use {
            // 같은 세션이 끊기지 않고 다음 문장부터 쓰기만 막힙니다.
            assertEquals(0, it.count("SELECT count(*) FROM items"))
            assertSqlState(SizeGuard.WRITE_LOCKED_SQLSTATE) { it.execute("INSERT INTO items (name) VALUES ('x')") }
            service.unlockWrites(appId)
            it.execute("INSERT INTO items (name) VALUES ('after')")
            assertEquals(1, it.count("SELECT count(*) FROM items"))
        }
        assertFailsWith<SQLException> { writer.execute("SELECT 1") }
        writer.close()
    }

    @Test
    fun `용량은 DB마다 한도를 예약한 것으로 세고 모자라면 ERR-ADB-01로 막는다`() {
        val service = service(appShare = DataSize.ofMegabytes(1000))
        val appId = insertApp()
        service.prepareApp(appId)
        val first = service.reserve(appId, AppDbEnv.DEV)
        service.reserve(appId, AppDbEnv.PROD)

        assertEquals(ErrorCode.APP_DB_SPACE_EXHAUSTED, assertFailsWith<BusinessException> { service.checkCapacity() }.errorCode)
        assertEquals(
            ErrorCode.APP_DB_SPACE_EXHAUSTED,
            assertFailsWith<BusinessException> { service.reserve(appId, AppDbEnv.DEV) }.errorCode,
        )
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM app_database WHERE app_id = ?", Long::class.java, appId))

        // 만들다 실패한 DB를 버리면 예약을 돌려줍니다.
        service.discard(first.id)
        assertEquals(AppDatabaseStatus.DROPPED, repository().get(first.id).status)
        assertNotNull(repository().get(first.id).droppedAt)
        service.checkCapacity()

        // 실제 남은 공간이 플랫폼 예약 + 새 DB 몫보다 적으면 막고, 읽지 못하면 만들지 않습니다.
        freeBytes = { DataSize.ofGigabytes(10).toBytes() + DataSize.ofMegabytes(499).toBytes() }
        assertEquals(ErrorCode.APP_DB_SPACE_EXHAUSTED, assertFailsWith<BusinessException> { service.checkCapacity() }.errorCode)
        freeBytes = { DataSize.ofGigabytes(11).toBytes() }
        service.checkCapacity()
        freeBytes = { error("CloudWatch unavailable") }
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, assertFailsWith<BusinessException> { service.checkCapacity() }.errorCode)
    }

    @Test
    fun `activate는 이전 ACTIVE를 RETIRED로 바꾸고 테스트 DB는 백업 없이 지운다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val first = service.createTestDatabase(appId, "$appId-a")
        assertNull(service.activate(first.id))
        val second = service.createTestDatabase(appId, "$appId-b")
        service.recordMigrationDuration(second.id, 1234)

        assertEquals(first.id, service.activate(second.id)?.id)
        assertEquals(AppDatabaseStatus.RETIRED, repository().get(first.id).status)
        assertEquals(1234, repository().get(second.id).migrationDurationMs)

        assertNull(service.dropRetired(first.id))
        assertEquals(AppDatabaseStatus.DROPPED, repository().get(first.id).status)
        assertTrue(backups.objects.isEmpty())
        assertFalse(runtime().provisioner.databaseExists(first.name))
        assertTrue(service.measureSizes().containsKey(second.name))
        assertNotNull(repository().get(second.id).sizeBytes)
    }

    @Test
    fun `테스트 DB는 공개 DB를 잠그지 않고 복제하고 교체된 공개 DB는 백업한 뒤 지운다`() {
        requirePgTools()
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val prod = service.reserve(appId, AppDbEnv.PROD)
        service.build(prod.id)
        service.activate(prod.id)
        connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.ADMIN).use {
            it.execute("CREATE TABLE items (id bigserial PRIMARY KEY, name text NOT NULL)")
            it.execute(
                "CREATE OR REPLACE TRIGGER ${SizeGuard.TRIGGER} AFTER INSERT OR UPDATE ON items FOR EACH STATEMENT EXECUTE FUNCTION ${SizeGuard.FUNCTION}",
            )
        }
        connect(
            prod.name,
            appId,
            AppDbEnv.PROD,
            AppDbAccount.RW,
        ).use { it.execute("INSERT INTO items (name) VALUES ('public-1'), ('public-2')") }

        val dev = service.createTestDatabase(appId, "$appId-a")

        connect(dev.name, appId, AppDbEnv.DEV, AppDbAccount.RW).use { rw ->
            assertEquals(2, rw.count("SELECT count(*) FROM items"))
            // 복제본에도 제한 계정 권한과 시퀀스, 크기 확인 트리거가 그대로입니다.
            rw.execute("INSERT INTO items (name) VALUES ('test-only')")
            assertEquals(1, rw.count("SELECT count(*) FROM pg_trigger WHERE tgname = '${SizeGuard.TRIGGER}'"))
        }
        connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use { assertEquals(2, it.count("SELECT count(*) FROM items")) }

        // 공개 승인 전환: 잠금 → 새 공개 DB 복제 → 전환 → 이전 DB 닫기 → 해제 → 백업 뒤 삭제
        val next = service.reserve(appId, AppDbEnv.PROD, publishRequestId = null)
        service.lockWrites(appId)
        service.build(next.id, cloneFromId = prod.id)
        assertEquals(prod.id, service.activate(next.id)?.id)
        val oldSession = connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW)
        assertEquals(1, service.closeRetired(prod.id))
        assertSqlState("42501") { connect(prod.name, appId, AppDbEnv.PROD, AppDbAccount.RW).close() }
        assertFailsWith<SQLException> { oldSession.execute("SELECT 1") }
        oldSession.close()
        service.unlockWrites(appId)
        connect(next.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use {
            it.execute("INSERT INTO items (name) VALUES ('public-3')")
            assertEquals(3, it.count("SELECT count(*) FROM items"))
        }

        val key = service.dropRetired(prod.id)
        assertEquals("backup/$appId/db/${prod.name}.dump", key)
        assertTrue(backups.objects.getValue(key!!).isNotEmpty())
        assertEquals(key, repository().get(prod.id).backupKey)
        assertFalse(runtime().provisioner.databaseExists(prod.name))

        // 롤백 복원: 백업을 새 DB에 되살립니다.
        val restored = service.reserve(appId, AppDbEnv.PROD)
        service.restoreBackup(restored.id, key)
        connect(restored.name, appId, AppDbEnv.PROD, AppDbAccount.RW).use { assertEquals(2, it.count("SELECT count(*) FROM items")) }
    }

    @Test
    fun `복원이 실패하면 행은 CREATING으로 남고 discard로 지운다`() {
        requirePgTools()
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val target = service.reserve(appId, AppDbEnv.PROD)
        backups.objects["backup/$appId/db/broken.dump"] = "not a dump".toByteArray()

        val error = assertFailsWith<PgToolException> { service.restoreBackup(target.id, "backup/$appId/db/broken.dump") }
        assertTrue(error.message!!.contains("pg_restore"))
        assertEquals(AppDatabaseStatus.CREATING, repository().get(target.id).status)
        service.discard(target.id)
        assertFalse(runtime().provisioner.databaseExists(target.name))
    }

    @Test
    fun `앱을 지우면 모든 앱 DB와 역할, pod 접속 수단을 지운다`() {
        val service = service()
        val appId = insertApp()
        service.prepareApp(appId)
        val dev = service.createTestDatabase(appId, "$appId-a")
        val prod = service.reserve(appId, AppDbEnv.PROD)

        service.deleteApp(appId)

        assertTrue(repository().findLive(appId).isEmpty())
        assertFalse(runtime().provisioner.databaseExists(dev.name))
        assertFalse(runtime().provisioner.databaseExists(prod.name))
        assertEquals(
            0,
            jdbcTemplate.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname LIKE ?", Long::class.java, "app-$appId.%"),
        )
        assertEquals(listOf(appId), access.revoked)
    }

    @Test
    fun `기능 플래그가 꺼져 있으면 아무 작업도 하지 않는다`() {
        val disabled = AppDatabaseService(repository(), TransactionTemplate(transactionManager), null)
        assertFalse(disabled.isEnabled)
        assertFailsWith<AppDbDisabledException> { disabled.checkCapacity() }
        assertFailsWith<AppDbDisabledException> { disabled.prepareApp(1) }
        assertFailsWith<AppDbDisabledException> { disabled.activate(1) }
    }

    private fun properties(
        perDatabase: DataSize = DataSize.ofMegabytes(500),
        appShare: DataSize = DataSize.ofGigabytes(20),
    ) = AppDbProperties(
        enabled = true,
        auth = AppDbAuth.PASSWORD,
        host = postgres.host,
        port = postgres.getMappedPort(5432),
        provisionerPassword = PROVISIONER_PASSWORD,
        localPasswordKey = "test-local-password-key",
        pgBin = pgBin().orEmpty(),
        writeDrainTimeout = Duration.ofMillis(500),
        toolTimeout = Duration.ofMinutes(2),
        capacity = AppDbProperties.Capacity(perDatabase = perDatabase, appShare = appShare),
    )

    private var current: AppDatabaseService.Runtime? = null

    private fun runtime(): AppDatabaseService.Runtime = current ?: service().let { checkNotNull(current) }

    private fun service(
        perDatabase: DataSize = DataSize.ofMegabytes(500),
        appShare: DataSize = DataSize.ofGigabytes(20),
    ): AppDatabaseService {
        val properties = properties(perDatabase, appShare)
        val transactions = TransactionTemplate(transactionManager)
        val built =
            AppDbConfiguration.runtime(
                properties,
                repository(),
                jdbcTemplate,
                transactions,
                jsonMapper,
                freeStorage = { freeBytes() },
                workloadAccess = access,
            )
        current =
            AppDatabaseService.Runtime(built.capacity, built.provisioner, built.connector, built.tools, backups, built.workloadAccess)
        return AppDatabaseService(repository(), transactions, current)
    }

    private fun repository() = AppDatabaseRepository(jdbcTemplate)

    private fun credentials() = PasswordAppDbCredentials("test-local-password-key", "gscode_app_provisioner", PROVISIONER_PASSWORD)

    private fun connect(
        database: String,
        appId: Long,
        env: AppDbEnv,
        account: AppDbAccount,
    ): Connection = runtime().connector.endpoint(database, AppDbNames.role(appId, env, account)).connect()

    private fun guardEnv(
        database: AppDatabase,
        appId: Long,
    ): Map<String, String> {
        val admin = AppDbNames.role(appId, AppDbEnv.DEV, AppDbAccount.ADMIN)
        return mapOf(
            "PGHOST" to postgres.host,
            "PGPORT" to postgres.getMappedPort(5432).toString(),
            "PGDATABASE" to database.name,
            "PGUSER" to admin,
            "PGPASSWORD" to credentials().password(admin),
            "GSCODE_DB_AUTH" to "password",
        )
    }

    /** DB 변경 0010 「운영 계정 SQL」의 로컬판입니다. 컨테이너는 테스트 전체가 함께 쓰므로 한 번만 만듭니다. */
    private fun ensureProvisioner() {
        val exists = jdbcTemplate.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname = 'gscode_app_provisioner'", Long::class.java)
        if (exists == 1L) return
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

    private fun insertApp(): Long {
        val domain = "app-" + UUID.randomUUID().toString().take(8)
        return id(
            "INSERT INTO app (name, type, category, owner_id, template_id, domain) " +
                "VALUES ('$domain', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, '$domain') RETURNING app_id",
        )
    }

    private fun id(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun connLimit(role: String): Int? =
        jdbcTemplate.queryForObject("SELECT rolconnlimit FROM pg_roles WHERE rolname = ?", Int::class.java, role)

    private fun roleSettings(role: String): Set<String> =
        jdbcTemplate
            .queryForList(
                "SELECT unnest(setconfig) FROM pg_db_role_setting WHERE setrole = (SELECT oid FROM pg_roles WHERE rolname = ?) AND setdatabase = 0",
                String::class.java,
                role,
            ).filterNotNull()
            .toSet()

    private fun requirePgTools() {
        val available = pgBin() != null
        if (System.getenv("APP_DB_TEST_REQUIRE_PG_TOOLS") == "true") {
            check(available) { "PostgreSQL 16 pg_dump·pg_restore가 없습니다(APP_DB_TEST_PG_BIN)." }
        }
        assumeTrue(available, "PostgreSQL 16 pg_dump·pg_restore가 없어 복제·백업 테스트를 건너뜁니다.")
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

    /** pg 도구가 있는 폴더입니다. 없으면 null, PATH에 있으면 빈 문자열입니다. */
    private fun pgBin(): String? {
        System.getenv("APP_DB_TEST_PG_BIN")?.takeIf { it.isNotBlank() }?.let { dir ->
            return dir.takeIf { File(it, "pg_dump").canExecute() || File(it, "pg_dump.exe").canExecute() }
        }
        val onPath =
            System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
                File(dir, "pg_dump").canExecute() || File(dir, "pg_dump.exe").canExecute()
            }
        return if (onPath) "" else null
    }

    private class RecordingWorkloadAccess : AppDbWorkloadAccess {
        val granted = mutableListOf<Long>()
        val revoked = mutableListOf<Long>()

        override fun grant(appId: Long) {
            if (appId !in granted) granted += appId
        }

        override fun revoke(appId: Long) {
            revoked += appId
        }
    }

    private class MemoryBackupStore : AppDbBackupStore {
        val objects = mutableMapOf<String, ByteArray>()
        var failWrites = false

        override fun put(
            key: String,
            file: Path,
        ) {
            check(!failWrites) { "백업 저장 실패" }
            objects.putIfAbsent(key, Files.readAllBytes(file))
        }

        override fun <T> withDownload(
            key: String,
            consume: (Path) -> T,
        ): T {
            val file = Files.createTempFile("test-restore-", ".dump")
            try {
                Files.write(file, objects.getValue(key))
                return consume(file)
            } finally {
                Files.deleteIfExists(file)
            }
        }
    }

    private companion object {
        const val PROVISIONER_PASSWORD = "local-provisioner-password"
    }
}
