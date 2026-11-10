package kr.co.gscode.deployment.sampledata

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
import kr.co.gscode.deployment.manifest.ReleaseSharedData
import kr.co.gscode.deployment.manifest.SAMPLE_ENV
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.shareddata.SharedDataService
import kr.co.gscode.deployment.shareddata.SharedDataTestDatabase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.repository.findByIdOrNull
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 개발용 샘플 데이터셋(ADR 0056)의 공용 PostgreSQL 흐름을 실제 PostgreSQL 16에서 봅니다.
 * 개발 중인 앱의 데이터 소스(승인 전)로 확인용 계정만 샘플 DB를 읽고, 확인용 release 값과 샘플 내려받기(DS-06)가 맞는지 확인합니다.
 * 테스트에서는 공용 데이터 테스트 DB를 샘플 DB로 씁니다.
 */
@IntegrationTest
@Import(SampleDataFlowTest.SampleDataTestConfiguration::class)
class SampleDataFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val sharedDataService: SharedDataService,
    @Autowired private val sampleDataService: SampleDataService,
    @Autowired private val postgres: PostgreSQLContainer,
) {
    private var ownerId = 0L
    private var projectId = 0L
    private var tableSourceId = 0L
    private var athenaSourceId = 0L

    @BeforeEach
    fun setUp() {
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
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('샘플 게시판', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'sample-board', 'gscode-apps/sample-board')
                RETURNING app_id
                """.trimIndent(),
            )
        tableSourceId =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', 'station_sales', '{READ}', '주유소 판매') RETURNING data_source_id",
            )
        athenaSourceId =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', 'oil_prices', '{READ}', '유가') RETURNING data_source_id",
            )
        // 프로젝트를 만들 때 고른 데이터 소스입니다. 공개 승인 전이라 granted_at이 없습니다.
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", projectId, tableSourceId)
    }

    @AfterEach
    fun cleanUp() {
        runCatching { appDatabaseService.deleteApp(projectId) }
        listOf("app_data_source", "app", "data_source", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `개발 중인 앱의 데이터 소스는 승인 전에도 확인용 계정만 샘플 DB를 읽고, 데이터 소스를 빼면 거둔다`() {
        sharedDataService.reconcile()

        connect(AppDbEnv.DEV).use { assertEquals(1, it.count("SELECT count(*) FROM station_sales")) }
        assertSqlState("42501") { connect(AppDbEnv.PROD).close() }

        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", projectId)
        sharedDataService.reconcile()
        assertSqlState("42501") { connect(AppDbEnv.DEV).close() }
    }

    @Test
    fun `확인용 release에는 샘플 DB를 env dev로 적고, 공용 데이터 테이블이 없는 앱은 적지 않는다`() {
        val values = transactions().execute { sampleDataService.devValues(checkNotNull(appRepository.findByIdOrNull(projectId))) }!!
        assertEquals(ReleaseSharedData(SharedDataTestDatabase.DATABASE, SAMPLE_ENV), values.sharedData)
        assertNull(values.dataLake, "Athena·오브젝트 스토리지 샘플은 이 환경에서 꺼져 있습니다.")

        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", projectId)
        val none = transactions().execute { sampleDataService.devValues(checkNotNull(appRepository.findByIdOrNull(projectId))) }!!
        assertNull(none.sharedData)
    }

    @Test
    fun `샘플 내려받기는 공용 PostgreSQL의 열과 미리보기를 주고, 꺼진 종류와 없는 테이블은 이유를 알려준다`() {
        mockMvc
            .get("/api/v1/data-sources/$tableSourceId/sample") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.available") { value(true) }
                jsonPath("$.data.sample") { value("${SharedDataTestDatabase.DATABASE}.public.station_sales") }
                jsonPath("$.data.columns[1].name") { value("station") }
                jsonPath("$.data.columns[2].type") { value("integer") }
                jsonPath("$.data.preview[0][1]") { value("예시 주유소") }
                // 샘플 버킷을 설정하지 않은 환경이라 내려받기 주소는 없습니다.
                jsonPath("$.data.download") { doesNotExist() }
            }

        mockMvc
            .get("/api/v1/data-sources/$athenaSourceId/sample") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.available") { value(false) }
                jsonPath("$.data.unavailableReason") { exists() }
            }

        jdbcTemplate.update("UPDATE data_source SET key = 'missing_table' WHERE data_source_id = ?", tableSourceId)
        mockMvc
            .get("/api/v1/data-sources/$tableSourceId/sample") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.available") { value(false) }
            }

        mockMvc
            .get("/api/v1/data-sources/999999/sample") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-DS-01") }
            }
        mockMvc.get("/api/v1/data-sources/$tableSourceId/sample").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `CSV 값은 쉼표·따옴표·줄바꿈이 있으면 따옴표로 감싸고 빈 칸은 비운다`() {
        assertEquals("plain", SampleDataService.csvValue("plain"))
        assertEquals("\"a,b\"", SampleDataService.csvValue("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", SampleDataService.csvValue("say \"hi\""))
        assertEquals("\"line\nbreak\"", SampleDataService.csvValue("line\nbreak"))
        assertEquals("", SampleDataService.csvValue(null))
    }

    private fun transactions() = TransactionTemplate(transactionManager)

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

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /** 앱 DB 제공 모듈을 켜고, 공용 데이터 테스트 DB를 개발용 샘플 DB로 씁니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class SampleDataTestConfiguration {
        @Bean
        @Primary
        fun sampleDataAppDatabaseService(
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
                    sampleDataDatabase = SharedDataTestDatabase.DATABASE,
                )
            return AppDatabaseService(repository, transactions, runtime)
        }
    }

    private companion object {
        const val LOCAL_PASSWORD_KEY = "test-local-password-key"
    }
}
