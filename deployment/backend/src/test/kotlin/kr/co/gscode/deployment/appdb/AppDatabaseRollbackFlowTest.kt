package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.DevAppDatabaseFlowTest
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.manifest.RouteTarget
import kr.co.gscode.deployment.manifest.Routing
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.rollback.ReleaseRollbacker
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 앱 DB를 쓰는 앱의 롤백(DEP-13, ADR 0035 6절 「롤백」, S15P31A406-351)을 실제 PostgreSQL 16과 PG 도구로 끝까지 봅니다.
 * 버전 A가 쓰던 공개 DB는 B를 공개할 때 백업하고 지웠습니다. A로 되돌리면 그 백업을 새 DB에 복원해 공개 DB로 쓰고, B가 쓰던 공개 DB는 백업한 뒤 지웁니다.
 * 다시 B로 되돌리면 롤백 때 만든 B의 백업을, 그다음 A로 되돌리면 롤백이 복원했던 DB의 백업을 씁니다.
 *
 * PostgreSQL 16 `pg_dump`·`pg_restore`가 필요합니다. 없으면 건너뛰고, CI의 `deployment-app-db-tests` 잡은 `APP_DB_TEST_REQUIRE_PG_TOOLS=true`로 돌립니다.
 * 공개 상태는 확인용 배포·승인을 거치지 않고 앱 DB 제공 모듈과 배포 정의로 직접 만듭니다. 백업은 메모리에 둡니다.
 */
@IntegrationTest
@Import(AppDatabaseRollbackFlowTest.RollbackAppDbConfiguration::class)
class AppDatabaseRollbackFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val service: AppDatabaseService,
    @Autowired private val repository: AppDatabaseRepository,
    @Autowired private val backups: MemoryBackupStore,
    @Autowired private val rollbacker: ReleaseRollbacker,
) {
    private val tasks = CopyOnWriteArrayList<Runnable>()
    private var ownerId = 0L
    private var projectId = 0L
    private val appJob: String
        get() = "notice-board-$projectId"

    @BeforeEach
    fun setUp() {
        requirePgTools()
        store.reset()
        argoCd.reset()
        store.enabled = true
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        rollbacker.dispatch = { tasks += it }
        rollbacker.pollInterval = Duration.ofMillis(10)
        rollbacker.stepTimeout = Duration.ofMillis(300)
        ownerId =
            queryForId(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'EMP-owner', 'owner@example.com', 'DEVELOPER') RETURNING member_id",
            )
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, status)
                VALUES ('공지 게시판', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'notice-board', 'gscode-apps/notice-board', 'OPERATING')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        rollbacker.dispatch = { it.run() }
        if (projectId != 0L) runCatching { service.deleteApp(projectId) }
        store.reset()
        argoCd.reset()
        backups.objects.clear()
        listOf(
            "app_rollback",
            "app_database",
            "publish_request",
            "app",
            "template",
            "member",
        ).forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `그 버전이 쓰던 공개 DB 백업을 복원해 공개 DB로 쓰고, 지금 공개 DB는 백업한 뒤 지운다`() {
        val versionA = insertApproved(image('a'), store.now.minusDays(2))
        val versionB = insertApproved(image('b'), store.now.minusDays(1))
        service.prepareApp(projectId)
        // A를 공개했고, A의 공개 DB에 데이터를 넣었습니다.
        val dbA = service.reserve(projectId, AppDbEnv.PROD, publishRequestId = versionA)
        service.build(dbA.id)
        service.activate(dbA.id)
        admin(dbA).use {
            it.execute("CREATE TABLE items(name text)")
            it.execute("INSERT INTO items VALUES ('a-1')")
        }
        // B를 공개하며 A의 공개 DB를 복제하고, A의 공개 DB는 백업한 뒤 지웠습니다. 그 뒤 B에 데이터가 들어왔습니다.
        val dbB = service.reserve(projectId, AppDbEnv.PROD, publishRequestId = versionB)
        service.build(dbB.id, cloneFromId = dbA.id)
        service.activate(dbB.id)
        service.closeRetired(dbA.id)
        service.unlockWrites(projectId)
        service.dropRetired(dbA.id)
        rw(dbB).use { it.execute("INSERT INTO items VALUES ('b-2')") }
        publish(image('b'), ReleaseDatabase(dbB.name, "prod"))

        mockMvc.get("/api/v1/projects/$projectId/versions") { auth() }.andExpect {
            jsonPath("$.data.appDatabase") { value(true) }
            jsonPath("$.data.versions[0].publishRequestId") { value(versionA) }
            jsonPath("$.data.versions[0].available") { value(true) }
        }

        // A로 되돌립니다: A의 백업(a-1)을 복원하고 B 뒤에 들어온 b-2는 사라집니다.
        val restoredA = rollBack(versionA)
        assertEquals(listOf("a-1"), items(restoredA))
        assertEquals(AppDatabaseStatus.DROPPED, repository.get(dbB.id).status, "B가 쓰던 공개 DB는 백업한 뒤 지웁니다.")
        assertTrue(backups.objects.containsKey("backup/$projectId/db/${dbB.name}.dump"))
        rw(restoredA).use { it.execute("INSERT INTO items VALUES ('a-3')") }

        // 다시 B로 되돌리면 롤백할 때 만든 B의 백업(a-1, b-2)을 씁니다.
        val restoredB = rollBack(versionB)
        assertEquals(listOf("a-1", "b-2"), items(restoredB))

        // 그다음 A로 되돌리면 롤백이 복원했던 A의 DB(a-1, a-3)를 B로 바꿀 때 만든 백업을 씁니다.
        val again = rollBack(versionA)
        assertEquals(listOf("a-1", "a-3"), items(again))
    }

    /** [version]으로 되돌리고 끝까지 진행한 뒤, 공개 DB가 된 복원 DB를 돌려줍니다. */
    private fun rollBack(version: Long): AppDatabase {
        val previous = checkNotNull(repository.findActive(projectId, AppDbEnv.PROD))
        mockMvc
            .post("/api/v1/projects/$projectId/rollback") {
                auth()
                contentType = MediaType.APPLICATION_JSON
                content = """{"targetVersion": $version, "confirmDataLoss": true}"""
            }.andExpect { status { isAccepted() } }
        val release = checkNotNull(rollbackColumn("deployment_id"))
        val next = "commit-${store.commits.size + 1}"
        argoCd.applications[AppDirectory(app()).releaseApplication(release)] = ArgoApplication("Synced", next, "Healthy", "Succeeded", next)
        while (tasks.isNotEmpty()) tasks.removeAt(0).run()

        assertEquals("SUCCEEDED", rollbackColumn("status::text"), rollbackColumn("error"))
        assertEquals("UNLOCK_WRITES", rollbackColumn("step::text"))
        val restored = assertNotNull(repository.findActive(projectId, AppDbEnv.PROD))
        assertEquals(release, restored.deploymentId)
        assertEquals(AppDatabaseStatus.DROPPED, repository.get(previous.id).status)
        val manifest = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/$release/values.yaml"]))
        assertEquals(ReleaseDatabase(restored.name, "prod"), manifest.database)
        assertEquals(release, Routing.parse(store.files["apps/$appJob/routing.yaml"]).prod?.release)
        assertEquals(
            jdbcTemplate.queryForObject(
                "SELECT image_name FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                version,
            ),
            jdbcTemplate.queryForObject("SELECT deploy_image_name FROM app WHERE app_id = ?", String::class.java, projectId),
        )
        assertTrue(writeGranted(), "쓰기 잠금을 풉니다.")
        return restored
    }

    private fun publish(
        imageName: String,
        database: ReleaseDatabase,
    ) {
        jdbcTemplate.update(
            "UPDATE app SET deploy_image_name = ?, develop_image_name = ? WHERE app_id = ?",
            imageName,
            imageName,
            projectId,
        )
        val release = "$projectId-${"b".repeat(32)}"
        store.files["apps/$appJob/routing.yaml"] = Routing(dev = RouteTarget(release), prod = RouteTarget(release)).render()
        store.files["apps/$appJob/releases/$release/values.yaml"] =
            ReleaseManifest(release, "app-$projectId", image = imageName, database = database).render()
    }

    /** 공개 제한 계정이 쓰기 묶음 역할에 들어 있는지(쓰기 잠금이 풀렸는지)입니다. */
    private fun writeGranted(): Boolean =
        jdbcTemplate.queryForObject(
            """
            SELECT count(*) FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.roleid JOIN pg_roles u ON u.oid = m.member
            WHERE r.rolname = ? AND u.rolname = ?
            """.trimIndent(),
            Int::class.java,
            AppDbNames.writeRole(projectId, AppDbEnv.PROD),
            AppDbNames.role(projectId, AppDbEnv.PROD, AppDbAccount.RW),
        ) == 1

    private fun items(database: AppDatabase): List<String> =
        rw(database).use { connection ->
            connection.createStatement().use { s ->
                s.executeQuery("SELECT name FROM items ORDER BY name").use { rs ->
                    buildList { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }

    private fun admin(database: AppDatabase): Connection = service.connect(database, AppDbAccount.ADMIN)

    private fun rw(database: AppDatabase): Connection = service.connect(database, AppDbAccount.RW)

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun insertApproved(
        imageName: String,
        closedAt: OffsetDateTime,
    ): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at)
            VALUES (?, ?, ?, '변경 내용', 'APPROVED', ?) RETURNING publish_request_id
            """.trimIndent(),
            projectId,
            ownerId,
            imageName,
            closedAt,
        )

    private fun rollbackColumn(column: String): String? =
        jdbcTemplate.queryForObject(
            "SELECT $column FROM app_rollback WHERE app_id = ? ORDER BY app_rollback_id DESC LIMIT 1",
            String::class.java,
            projectId,
        )

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth() {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
    }

    private fun app() = checkNotNull(appRepository.findById(projectId).orElse(null))

    private fun image(digit: Char) = "registry.example.com/apps/notice-board-$projectId@sha256:${digit.toString().repeat(64)}"

    private fun queryForId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun requirePgTools() {
        val available = pgBin() != null
        if (System.getenv("APP_DB_TEST_REQUIRE_PG_TOOLS") == "true") {
            check(available) { "PostgreSQL 16 pg_dump·pg_restore가 없습니다(APP_DB_TEST_PG_BIN)." }
        }
        assumeTrue(available, "PostgreSQL 16 pg_dump·pg_restore가 없어 앱 DB 롤백 테스트를 건너뜁니다.")
    }

    /** 백업을 S3 대신 메모리에 둡니다. */
    class MemoryBackupStore : AppDbBackupStore {
        val objects = ConcurrentHashMap<String, ByteArray>()

        override fun put(
            key: String,
            file: Path,
        ) {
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

    /** 앱 DB 제공 모듈을 켜서 테스트 컨테이너 PostgreSQL에 비밀번호 경로로 연결하고, PG 도구와 메모리 백업을 씁니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class RollbackAppDbConfiguration {
        @Bean
        fun rollbackBackups() = MemoryBackupStore()

        @Bean
        @Primary
        fun rollbackAppDatabaseService(
            jdbcTemplate: JdbcTemplate,
            transactionManager: PlatformTransactionManager,
            postgres: PostgreSQLContainer,
            repository: AppDatabaseRepository,
            rollbackBackups: MemoryBackupStore,
        ): AppDatabaseService {
            ensureProvisioner(jdbcTemplate, postgres)
            val properties =
                AppDbProperties(
                    enabled = true,
                    auth = AppDbAuth.PASSWORD,
                    host = postgres.host,
                    port = postgres.getMappedPort(5432),
                    provisionerPassword = PROVISIONER_PASSWORD,
                    localPasswordKey = "test-local-password-key",
                    pgBin = pgBin() ?: "/nonexistent-pg-bin",
                    writeDrainTimeout = Duration.ofMillis(500),
                    toolTimeout = Duration.ofSeconds(30),
                )
            val transactions = TransactionTemplate(transactionManager)
            val base =
                AppDbConfiguration.runtime(
                    properties,
                    repository,
                    jdbcTemplate,
                    transactions,
                    JsonMapper.builder().build(),
                    freeStorage = DevAppDatabaseFlowTest.TestFreeStorage(),
                    workloadAccess = DevAppDatabaseFlowTest.RecordingWorkloadAccess(),
                )
            val runtime =
                AppDatabaseService.Runtime(
                    base.capacity,
                    base.provisioner,
                    base.connector,
                    base.tools,
                    rollbackBackups,
                    base.workloadAccess,
                )
            return AppDatabaseService(repository, transactions, runtime)
        }

        private fun ensureProvisioner(
            jdbcTemplate: JdbcTemplate,
            postgres: PostgreSQLContainer,
        ) {
            val exists =
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM pg_roles WHERE rolname = 'gscode_app_provisioner'",
                    Long::class.java,
                )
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

        private companion object {
            const val PROVISIONER_PASSWORD = "local-provisioner-password"
        }
    }

    private companion object {
        /** pg 도구가 있는 폴더입니다. 없으면 null, PATH에 있으면 빈 문자열입니다(`AppDatabaseIntegrationTest`와 같음). */
        fun pgBin(): String? {
            System.getenv("APP_DB_TEST_PG_BIN")?.takeIf { it.isNotBlank() }?.let { dir ->
                return dir.takeIf { File(it, "pg_dump").canExecute() || File(it, "pg_dump.exe").canExecute() }
            }
            val onPath =
                System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
                    File(dir, "pg_dump").canExecute() || File(dir, "pg_dump.exe").canExecute()
                }
            return if (onPath) "" else null
        }
    }
}
