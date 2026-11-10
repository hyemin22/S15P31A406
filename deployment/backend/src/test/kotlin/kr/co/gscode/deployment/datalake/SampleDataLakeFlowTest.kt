package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.SAMPLE_ENV
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.shareddata.SharedDataApprovalFlowTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.repository.findByIdOrNull
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Athena·오브젝트 스토리지 개발용 샘플(ADR 0054)을 실제 PostgreSQL 16에서 봅니다. AWS는 가짜입니다.
 * 개발 중인 앱의 데이터 소스(승인 전)로 확인용 연결(`dev-rw`)에만 샘플 세션 정책을 넣고, 앱별 공간 업로드 한도를 넘으면 그 앱 공간만 막는지 확인합니다.
 */
@IntegrationTest
@Import(SharedDataApprovalFlowTest.SharedDataConfiguration::class, SampleDataLakeFlowTest.SampleDataLakeTestConfiguration::class)
class SampleDataLakeFlowTest(
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val dataLakeService: DataLakeService,
    @Autowired private val usage: SampleUsage,
    @Autowired private val blockPolicy: SampleBlockPolicy,
) {
    private val prodAccess get() = DataLakeTestBeans.prodAccess
    private val sampleAccess get() = DataLakeTestBeans.sampleAccess
    private var ownerId = 0L
    private var templateId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        prodAccess.policies.clear()
        sampleAccess.policies.clear()
        usage.usage.clear()
        ownerId =
            queryForId(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'EMP-owner', 'owner@example.com', 'DEVELOPER') RETURNING member_id",
            )
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId = insertApp("sample-lake")
    }

    @AfterEach
    fun cleanUp() {
        runCatching { appDatabaseService.deleteApp(projectId) }
        listOf("app_data_source", "app", "data_source", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `개발 중인 앱은 승인 전에도 확인용 연결에만 샘플 정책을 받고, 쓰기는 앱별 공간에만 하며 데이터 소스를 빼면 되돌린다`() {
        link(projectId, insertDataSource("ATHENA_TABLE", "station_sales", "{READ}"))
        link(projectId, insertDataSource("OBJECT_STORAGE", "$BUCKET/files/news/", "{CREATE,READ}"))

        dataLakeService.syncSample(projectId)

        val policy = assertNotNull(sampleAccess.policies[projectId])
        assertTrue("dbuser:*/app-$projectId.dev-rw" in policy, "확인용 계정으로만 앱 DB에 접속합니다.")
        assertTrue("table/$SAMPLE_GLUE/station_sales" in policy)
        assertTrue("arn:aws:s3:::$SAMPLE_BUCKET/athena/station_sales/*" in policy)
        assertTrue("arn:aws:s3:::$SAMPLE_BUCKET/objects/files/news/*" in policy)
        assertTrue("arn:aws:s3:::$SAMPLE_BUCKET/apps/app-$projectId/objects/files/news/*" in policy)
        assertTrue(BUCKET !in policy, "회사 데이터 버킷은 샘플 정책에 들어가지 않습니다.")
        assertNull(prodAccess.policies[projectId], "공개 연결은 승인 전이라 받지 않습니다.")

        val values =
            TransactionTemplate(transactionManager).execute {
                dataLakeService.devReleaseValue(checkNotNull(appRepository.findByIdOrNull(projectId)))
            }
        assertEquals(SAMPLE_ENV, values?.env)
        assertEquals(SAMPLE_GLUE, values?.database)
        assertEquals(SAMPLE_BUCKET, values?.sampleBucket)

        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", projectId)
        dataLakeService.syncSample(projectId)
        assertNull(sampleAccess.policies[projectId])
    }

    @Test
    fun `앱별 공간 업로드 한도를 넘은 앱 공간만 막고, 쓰기 권한이 없는 앱은 세지 않는다`() {
        link(projectId, insertDataSource("OBJECT_STORAGE", "$BUCKET/files/upload/", "{CREATE,READ}"))
        val readOnlyApp = insertApp("sample-read")
        link(readOnlyApp, insertDataSource("OBJECT_STORAGE", "$BUCKET/files/news/", "{READ}"))
        val space = ObjectStorageLocation(SAMPLE_BUCKET, "apps/app-$projectId/objects/")
        usage.usage[space] = FolderUsage(bytes = 300L * 1024 * 1024, files = 10, uploadsToday = 10)

        val blocked = assertNotNull(dataLakeService.sampleUploads).check()

        assertEquals(setOf(space), blocked)
        assertTrue("arn:aws:s3:::$SAMPLE_BUCKET/apps/app-$projectId/objects/*" in blockPolicy.document)
        assertTrue(usage.measured.none { it.path == "apps/app-$readOnlyApp/objects/" }, "쓰기 권한이 없는 앱 공간은 세지 않습니다.")

        // 지난 버전이 지워져 한도 아래로 내려가면 다음 확인에서 풉니다.
        usage.usage[space] = FolderUsage(bytes = 1024, files = 1, uploadsToday = 1)
        assertEquals(emptySet(), dataLakeService.sampleUploads!!.check())
        assertTrue(".gscode-upload-block-none" in blockPolicy.document)
        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", readOnlyApp)
        jdbcTemplate.update("DELETE FROM app WHERE app_id = ?", readOnlyApp)
    }

    private fun insertApp(domain: String): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
            VALUES ('$domain', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, '$domain', 'gscode-apps/$domain')
            RETURNING app_id
            """.trimIndent(),
        )

    private fun insertDataSource(
        target: String,
        key: String,
        permissions: String,
    ): Long =
        queryForId(
            "INSERT INTO data_source (target, key, permission, display_name) " +
                "VALUES ('$target', '$key', '$permissions', '$key') RETURNING data_source_id",
        )

    private fun link(
        appId: Long,
        dataSourceId: Long,
    ) {
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /** 샘플 Glue DB에는 샘플 버킷 안의 `station_sales`만 있습니다. */
    class SampleCatalog : AthenaTableCatalog {
        override fun location(name: AthenaTableName): ObjectStorageLocation? =
            ObjectStorageLocation(SAMPLE_BUCKET, "athena/${name.table}/")
                .takeIf { name == AthenaTableName(SAMPLE_GLUE, "station_sales") }

        override fun freshLocation(name: AthenaTableName): ObjectStorageLocation? = location(name)
    }

    /** 앱별 공간 사용량은 테스트가 정하고, 센 위치를 기억합니다. 정하지 않은 곳은 비어 있습니다. */
    class SampleUsage : ObjectStorageUsage {
        val usage = ConcurrentHashMap<ObjectStorageLocation, FolderUsage>()
        val measured = mutableListOf<ObjectStorageLocation>()

        override fun measure(
            location: ObjectStorageLocation,
            since: Instant,
            stopAtBytes: Long,
            stopAtFiles: Long,
        ): FolderUsage {
            measured += location
            return usage[location] ?: FolderUsage(0, 0, 0)
        }
    }

    class SampleBlockPolicy : UploadBlockPolicy {
        var document: String =
            """{"Version":"2012-10-17","Statement":[{"Sid":"BlockFullUploadFolders","Effect":"Deny","Action":"s3:PutObject",""" +
                """"Resource":["arn:aws:s3:::$SAMPLE_BUCKET/${UploadQuota.NONE}"]}]}"""

        override fun current(): String = document

        override fun replace(document: String) {
            this.document = document
        }
    }

    /** 공개·확인용 연결을 따로 기록합니다. */
    object DataLakeTestBeans {
        val prodAccess = DataLakeApprovalFlowTest.RecordingDataLakeAccess()
        val sampleAccess = DataLakeApprovalFlowTest.RecordingDataLakeAccess()
    }

    @TestConfiguration(proxyBeanMethods = false)
    class SampleDataLakeTestConfiguration {
        @Bean
        fun sampleUsage() = SampleUsage()

        @Bean
        fun sampleBlockPolicy() = SampleBlockPolicy()

        @Bean
        @Primary
        fun sampleDataLakeService(
            appDatabaseService: AppDatabaseService,
            deployManifestService: DeployManifestService,
            jdbcTemplate: JdbcTemplate,
            eventPublisher: ApplicationEventPublisher,
            coordinator: kr.co.gscode.deployment.appdb.AppGrantCoordinator,
            usage: SampleUsage,
            blockPolicy: SampleBlockPolicy,
        ) = DataLakeService(
            appDatabaseService,
            deployManifestService,
            jdbcTemplate,
            eventPublisher,
            DataLakeService.Runtime(
                DataLakeProperties(roleArn = "arn:aws:iam::1:role/gscode-app-data", bucket = BUCKET, resultsBucket = RESULTS_BUCKET),
                "us-east-2",
                SampleCatalog(),
                DataLakeTestBeans.prodAccess,
                DataLakeApprovalFlowTest.FakeAthenaWorkgroups(),
                sample =
                    DataLakeService.Sample(
                        bucket = SAMPLE_BUCKET,
                        glueDatabase = SAMPLE_GLUE,
                        access = DataLakeTestBeans.sampleAccess,
                        uploadUsage = usage,
                        uploadBlockPolicy = blockPolicy,
                    ),
            ),
            coordinator,
        )
    }

    private companion object {
        const val BUCKET = "gscode-data-1"
        const val RESULTS_BUCKET = "gscode-athena-results-1"
        const val SAMPLE_BUCKET = "gscode-sample-data-1"
        const val SAMPLE_GLUE = "gscode_data_sample"
    }
}
