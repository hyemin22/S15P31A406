package kr.co.gscode.deployment.shareddata

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbConfiguration
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.PasswordAppDbCredentials
import kr.co.gscode.deployment.deploy.DevAppDatabaseFlowTest
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import org.junit.jupiter.api.AfterEach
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
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 공용 데이터 DB 테이블을 데이터 소스로 앱에 연결하는 흐름(ADR 0041)을 실제 PostgreSQL 16에서 봅니다.
 * 앱 DB가 없는 앱의 공개 승인(APR-03) → 공개 제한 계정 권한·공개 release의 `sharedData`·`app.yaml`의 `sharedData: true`,
 * 운영 관리의 권한 회수(`granted_at` 비움) → 주기 정리로 권한 회수, 관리자 등록(DS-02)의 테이블·읽기 전용 확인을 확인합니다.
 */
@IntegrationTest
@Import(SharedDataApprovalFlowTest.SharedDataConfiguration::class)
class SharedDataApprovalFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val sharedDataService: SharedDataService,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private var ownerId = 0L
    private var reviewerId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private var readSourceId = 0L
    private val release = "dep-shared-1"
    private val image = "registry.example.com/app@sha256:" + "a".repeat(64)
    private val appJob: String
        get() = "shared-board-$projectId"

    @BeforeEach
    fun setUp() {
        store.reset()
        store.enabled = true
        store.now = OffsetDateTime.now()
        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        adminId = insertMember("admin", "ADMIN")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('공용 데이터 게시판', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'shared-board', 'gscode-apps/shared-board')
                RETURNING app_id
                """.trimIndent(),
            )
        readSourceId =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', 'station_sales', '{READ}', '주유소 판매') RETURNING data_source_id",
            )
        // 확인용 배포를 마친 상태: 개발 주소가 심사할 release를 가리킵니다.
        store.files["apps/$appJob/app.yaml"] = "name: $appJob\ndomain: shared-board\ntype: FE_BE\nnamespace: app-$projectId\n"
        store.files["apps/$appJob/routing.yaml"] = "dev:\n  release: $release\n"
        store.files[releaseFile()] = "release: $release\nnamespace: app-$projectId\nimage: $image\n"
    }

    @AfterEach
    fun cleanUp() {
        runCatching { appDatabaseService.deleteApp(projectId) }
        store.reset()
        listOf("notification", "app_data_source", "publish_request_data_source", "publish_request", "app", "data_source")
            .forEach { jdbcTemplate.update("DELETE FROM $it") }
        listOf("template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `공용 데이터를 담은 공개 요청을 승인하면 공개 계정만 그 테이블을 읽고, 권한을 회수하면 주기 정리가 거둔다`() {
        val publishRequestId = insertPublishRequest(readSourceId)

        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.status") { value("PROMOTING") }
            }

        val values = assertNotNull(ReleaseManifest.parse(store.files[releaseFile()]))
        assertEquals(SharedDataTestDatabase.DATABASE, values.sharedData?.database)
        assertNull(values.database, "앱 DB를 켜지 않은 앱은 앱 DB 없이 공용 데이터만 씁니다.")
        assertTrue(store.files["apps/$appJob/app.yaml"].orEmpty().contains("sharedData: true"))
        assertTrue(
            store.files["apps/$appJob/routing.yaml"].orEmpty().contains("prod:\n  release: $release\n"),
            "공개 주소가 심사한 release를 가리킵니다.",
        )

        connect(AppDbEnv.PROD).use { assertEquals(1, it.count("SELECT count(*) FROM station_sales")) }
        assertSqlState("42501") { connect(AppDbEnv.DEV).close() }

        // 운영 관리가 중지하면서 데이터 권한을 회수합니다(granted_at 비움). 주기 정리가 실제 DB 권한도 거둡니다.
        jdbcTemplate.update("UPDATE app_data_source SET granted_at = NULL WHERE app_id = ?", projectId)
        sharedDataService.reconcile()
        assertSqlState("42501") { connect(AppDbEnv.PROD).close() }

        // 다시 부여하면 다음 정리에서 돌아옵니다.
        jdbcTemplate.update("UPDATE app_data_source SET granted_at = now() WHERE app_id = ?", projectId)
        sharedDataService.reconcile()
        connect(AppDbEnv.PROD).use { assertEquals(1, it.count("SELECT count(*) FROM station_sales")) }
    }

    @Test
    fun `공용 데이터 없이 승인하면 release에 공용 데이터 DB를 적지 않는다`() {
        val other =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', 'sales', '{READ}', 'Athena 판매') RETURNING data_source_id",
            )
        val publishRequestId = insertPublishRequest(other)

        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isAccepted() } }

        assertNull(ReleaseManifest.parse(store.files[releaseFile()])?.sharedData)
        assertTrue(!store.files["apps/$appJob/app.yaml"].orEmpty().contains("sharedData"))
    }

    @Test
    fun `관리자가 공용 데이터 DB에 없는 테이블이나 쓰기 권한을 등록하면 그 칸의 오류로 거절한다`() {
        mockMvc
            .post("/api/v1/admin/data-sources") {
                auth(adminId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"target": "SHARED_RDBMS", "key": "missing_table", "permissions": ["READ"], "displayName": "없는 표"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.fields[0].field") { value("key") }
            }

        // 공용 데이터 DB는 읽기 전용이라 쓰기 권한은 받지 않습니다.
        mockMvc
            .post("/api/v1/admin/data-sources") {
                auth(adminId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"target": "SHARED_RDBMS", "key": "fuel_price", "permissions": ["READ", "CREATE"], "displayName": "유가"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.fields[0].field") { value("permissions") }
            }

        mockMvc
            .post("/api/v1/admin/data-sources") {
                auth(adminId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"target": "SHARED_RDBMS", "key": "fuel_price", "permissions": ["READ"], "displayName": "유가"}"""
            }.andExpect { status { isCreated() } }

        // 앱 전용 DB 권한이 섞이면 공용 데이터가 아니므로 확인하지 않습니다(이전 방식의 앱 전용 테이블).
        mockMvc
            .post("/api/v1/admin/data-sources") {
                auth(adminId)
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"target": "SHARED_RDBMS", "key": "legacy_table", "permissions": ["PRIVATE_APP_TABLE", "READ"], "displayName": "이전 표"}"""
            }.andExpect { status { isCreated() } }
    }

    private fun releaseFile() = "apps/$appJob/releases/$release/values.yaml"

    private fun insertPublishRequest(dataSourceId: Long): Long {
        val id =
            queryForId(
                "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result) " +
                    "VALUES ($projectId, $ownerId, '$image', '첫 공개', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id",
            )
        jdbcTemplate.update("INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)", id, dataSourceId)
        return id
    }

    private fun connect(env: AppDbEnv): Connection {
        val role = AppDbNames.role(projectId, env, AppDbAccount.RW)
        val password =
            PasswordAppDbCredentials(
                LOCAL_PASSWORD_KEY,
                "gscode_app_provisioner",
                SharedDataTestDatabase.PROVISIONER_PASSWORD,
            ).password(role)
        return DriverManager.getConnection(
            "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(5432)}/${SharedDataTestDatabase.DATABASE}",
            role,
            password,
        )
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

    private fun MockHttpServletRequestDsl.auth(memberId: Long) {
        val roles = if (memberId == adminId) setOf(PlatformRole.ADMIN) else emptySet()
        header(
            HttpHeaders.AUTHORIZATION,
            if (roles.isEmpty()) TestPlatformJwts.bearer(memberId) else TestPlatformJwts.bearer(memberId, roles),
        )
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                "VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$role') RETURNING member_id",
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /** 앱 DB 제공 모듈을 켜고 공용 데이터 DB를 테스트 컨테이너에 만듭니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class SharedDataConfiguration {
        @Bean
        @Primary
        fun sharedDataAppDatabaseService(
            jdbcTemplate: JdbcTemplate,
            transactionManager: PlatformTransactionManager,
            postgres: PostgreSQLContainer,
            repository: AppDatabaseRepository,
        ): AppDatabaseService {
            SharedDataTestDatabase.ensure(jdbcTemplate, postgres)
            val properties =
                AppDbProperties(
                    enabled = true,
                    auth = AppDbAuth.PASSWORD,
                    host = postgres.host,
                    port = postgres.getMappedPort(5432),
                    provisionerPassword = SharedDataTestDatabase.PROVISIONER_PASSWORD,
                    localPasswordKey = LOCAL_PASSWORD_KEY,
                    sharedDataDatabase = SharedDataTestDatabase.DATABASE,
                )
            val transactions = TransactionTemplate(transactionManager)
            val runtime =
                AppDbConfiguration.runtime(
                    properties,
                    repository,
                    jdbcTemplate,
                    transactions,
                    JsonMapper.builder().build(),
                    freeStorage = DevAppDatabaseFlowTest.TestFreeStorage(),
                    workloadAccess = DevAppDatabaseFlowTest.RecordingWorkloadAccess(),
                )
            return AppDatabaseService(repository, transactions, runtime)
        }
    }

    private companion object {
        const val LOCAL_PASSWORD_KEY = "test-local-password-key"
    }
}
