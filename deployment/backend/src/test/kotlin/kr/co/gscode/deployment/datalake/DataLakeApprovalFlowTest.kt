package kr.co.gscode.deployment.datalake

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseDataLake
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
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
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Athena 테이블·오브젝트 스토리지를 데이터 소스로 앱에 연결하는 흐름(ADR 0043)을 실제 PostgreSQL 16에서 봅니다.
 * AWS는 가짜입니다(Glue 위치 [FakeAthenaTableCatalog], Pod Identity 연결 [RecordingDataLakeAccess]).
 * 앱 DB가 없는 앱의 공개 승인(APR-03) → 공개 제한 계정 세션 정책·공개 release의 `dataLake`·`app.yaml`의 `dataLake: true`,
 * 운영 관리의 권한 회수(`granted_at` 비움) → 주기 정리로 되돌림, 관리자 등록(DS-02)의 읽기 전용·버킷 확인을 확인합니다.
 */
@IntegrationTest
@Import(SharedDataApprovalFlowTest.SharedDataConfiguration::class, DataLakeApprovalFlowTest.DataLakeTestConfiguration::class)
class DataLakeApprovalFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val dataLakeService: DataLakeService,
    @Autowired private val access: RecordingDataLakeAccess,
    @Autowired private val workgroups: FakeAthenaWorkgroups,
    @Autowired private val coordinator: kr.co.gscode.deployment.appdb.AppGrantCoordinator,
) {
    private var ownerId = 0L
    private var reviewerId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private val release = "dep-lake-1"
    private val image = "registry.example.com/app@sha256:" + "b".repeat(64)
    private val appJob: String
        get() = "lake-board-$projectId"

    @BeforeEach
    fun setUp() {
        store.reset()
        store.enabled = true
        store.now = OffsetDateTime.now()
        access.policies.clear()
        workgroups.enabled.clear()
        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        adminId = insertMember("admin", "ADMIN")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('데이터 레이크 게시판', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'lake-board', 'gscode-apps/lake-board')
                RETURNING app_id
                """.trimIndent(),
            )
        store.files["apps/$appJob/app.yaml"] = "name: $appJob\ndomain: lake-board\ntype: FE_BE\nnamespace: app-$projectId\n"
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
    fun `Athena 테이블과 오브젝트 스토리지를 담은 공개 요청을 승인하면 공개 계정에만 세션 정책을 넣고, 권한을 회수하면 주기 정리가 되돌린다`() {
        val table = insertDataSource("ATHENA_TABLE", "station_sales", "{READ}", "주유소 판매")
        val folder = insertDataSource("OBJECT_STORAGE", "$BUCKET/files/news/", "{CREATE,READ}", "뉴스")
        val publishRequestId = insertPublishRequest(table, folder)

        approve(publishRequestId)

        val values = assertNotNull(ReleaseManifest.parse(store.files[releaseFile()]))
        assertEquals(
            ReleaseDataLake("us-east-2", "gscode-app-$projectId", "gscode_data", "s3://$RESULTS_BUCKET/app-$projectId/"),
            values.dataLake,
        )
        assertNull(values.database, "앱 DB를 켜지 않은 앱은 앱 DB 없이 Athena·오브젝트 스토리지만 씁니다.")
        assertTrue(store.files["apps/$appJob/app.yaml"].orEmpty().contains("dataLake: true"))

        val policy = assertNotNull(access.policies[projectId])
        assertTrue("dbuser:*/app-$projectId.prod-rw" in policy, "세션 태그를 끈 연결이라 자기 공개 제한 계정 이름으로 DB에 접속합니다.")
        assertTrue("table/gscode_data/station_sales" in policy)
        assertTrue("arn:aws:s3:::$BUCKET/tables/station_sales/*" in policy)
        assertTrue("arn:aws:s3:::$BUCKET/files/news/*" in policy)
        assertTrue("s3:PutObject" in policy)
        assertTrue("s3:DeleteObject" !in policy, "삭제 권한을 받지 않은 폴더는 지울 수 없습니다.")
        assertTrue("workgroup/gscode-app-$projectId" in policy, "자기 작업 그룹만 씁니다.")
        assertEquals(true, workgroups.enabled[projectId], "Athena 테이블을 받으면 앱 작업 그룹을 만듭니다.")

        // 운영 관리가 중지하면서 데이터 권한을 회수합니다(granted_at 비움). 주기 정리가 연결을 앱 DB 역할로 되돌립니다.
        jdbcTemplate.update("UPDATE app_data_source SET granted_at = NULL WHERE app_id = ?", projectId)
        dataLakeService.reconcile()
        assertNull(access.policies[projectId])

        // 다시 부여하면 다음 정리에서 돌아옵니다.
        jdbcTemplate.update("UPDATE app_data_source SET granted_at = now() WHERE app_id = ?", projectId)
        dataLakeService.reconcile()
        assertEquals(policy, access.policies[projectId])
    }

    @Test
    fun `Glue에 없는 테이블은 권한에서 빼고, 데이터 소스가 바뀌어 Athena·오브젝트 스토리지가 없어지면 되돌린다`() {
        val table = insertDataSource("ATHENA_TABLE", "station_sales", "{READ}", "주유소 판매")
        val missing = insertDataSource("ATHENA_TABLE", "missing_table", "{READ}", "없는 표")
        approve(insertPublishRequest(table, missing))

        val policy = assertNotNull(access.policies[projectId])
        assertTrue("station_sales" in policy)
        assertTrue("missing_table" !in policy)

        val other = insertDataSource("SHARED_RDBMS", null, "{PRIVATE_APP_TABLE}", "앱 전용 DB")
        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", projectId)
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, now())", projectId, other)
        dataLakeService.reconcile()
        assertNull(access.policies[projectId])
    }

    @Test
    fun `세션 정책이 상한을 넘으면 배포 정의를 커밋하지 않고 ERR-DS-05로 승인하지 않는다`() {
        val tables = (1..40).map { insertDataSource("ATHENA_TABLE", "bulk_$it", "{READ}", "대량 $it") }
        val publishRequestId = insertPublishRequest(*tables.toLongArray())

        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-DS-05") }
            }

        assertTrue(store.commits.isEmpty(), "공개 주소 전환도 커밋하지 않습니다.")
        assertNull(access.policies[projectId])
        assertEquals(
            "PENDING",
            jdbcTemplate.queryForObject(
                "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                publishRequestId,
            ),
        )
    }

    @Test
    fun `관리자가 Glue에 없는 테이블·버킷 밖 테이블·다른 버킷·쓰기 권한 Athena 테이블을 등록하면 그 칸의 오류로 거절한다`() {
        register("ATHENA_TABLE", "missing_table", """["READ"]""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("key") }
        }
        register("ATHENA_TABLE", "outside_table", """["READ"]""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("key") }
        }
        register("ATHENA_TABLE", "station_sales", """["READ", "UPDATE"]""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("permissions") }
        }
        register("OBJECT_STORAGE", "other-bucket/files/", """["READ"]""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("key") }
        }

        register("ATHENA_TABLE", "gscode_data.station_sales", """["READ"]""").andExpect { status { isCreated() } }
        register("OBJECT_STORAGE", "$BUCKET/files/", """["READ", "CREATE", "DELETE"]""").andExpect { status { isCreated() } }
    }

    private fun approve(publishRequestId: Long) {
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.status") { value("PROMOTING") }
            }
    }

    private fun register(
        target: String,
        key: String,
        permissions: String,
    ) = mockMvc.post("/api/v1/admin/data-sources") {
        auth(adminId)
        contentType = MediaType.APPLICATION_JSON
        content = """{"target": "$target", "key": "$key", "permissions": $permissions, "displayName": "$key"}"""
    }

    private fun releaseFile() = "apps/$appJob/releases/$release/values.yaml"

    private fun insertDataSource(
        target: String,
        key: String?,
        permissions: String,
        displayName: String,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES (?::data_source_target, ?, ?::data_source_permission[], ?) RETURNING data_source_id",
                Long::class.java,
                target,
                key,
                permissions,
                displayName,
            ),
        )

    private fun insertPublishRequest(vararg dataSourceIds: Long): Long {
        val id =
            queryForId(
                "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result) " +
                    "VALUES ($projectId, $ownerId, '$image', '첫 공개', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id",
            )
        dataSourceIds.forEach {
            jdbcTemplate.update("INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)", id, it)
        }
        return id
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

    /** Glue에는 회사 데이터 버킷 안의 `station_sales`·`bulk_*`와 버킷 밖의 `outside_table`이 있습니다. */
    class FakeAthenaTableCatalog : AthenaTableCatalog {
        private val tables =
            mapOf(
                AthenaTableName("gscode_data", "station_sales") to ObjectStorageLocation(BUCKET, "tables/station_sales/"),
                AthenaTableName("gscode_data", "outside_table") to ObjectStorageLocation("other-bucket", "tables/outside/"),
            )

        override fun location(name: AthenaTableName): ObjectStorageLocation? =
            tables[name] ?: ObjectStorageLocation(BUCKET, "tables/${name.table}/").takeIf { name.table.startsWith("bulk_") }

        override fun freshLocation(name: AthenaTableName): ObjectStorageLocation? = location(name)
    }

    /** 앱마다 Pod Identity 연결에 넣은 세션 정책을 기억합니다. 앱 DB 역할로 되돌리면 지웁니다. */
    class RecordingDataLakeAccess : DataLakeAccess {
        val policies = ConcurrentHashMap<Long, String>()

        override fun apply(
            appId: Long,
            policy: String?,
        ) {
            if (policy == null) policies.remove(appId) else policies[appId] = policy
        }

        override fun currentPolicy(appId: Long): String? = policies[appId]
    }

    /** 작업 그룹을 만들고 켜고 끈 상태만 기억합니다. 조회 기록은 없습니다. */
    class FakeAthenaWorkgroups : AthenaWorkgroups {
        val enabled = ConcurrentHashMap<Long, Boolean>()

        override fun ensure(appId: Long) {
            enabled.putIfAbsent(appId, true)
        }

        override fun delete(appId: Long) {
            enabled.remove(appId)
        }

        override fun appIds(): List<Long> = enabled.keys.sorted()

        override fun isEnabled(appId: Long): Boolean? = enabled[appId]

        override fun setEnabled(
            appId: Long,
            enabled: Boolean,
        ) {
            this.enabled[appId] = enabled
        }

        override fun runs(
            appId: Long,
            nextToken: String?,
        ) = AthenaQueryPage(emptyList(), null)
    }

    @TestConfiguration(proxyBeanMethods = false)
    class DataLakeTestConfiguration {
        @Bean
        fun recordingDataLakeAccess() = RecordingDataLakeAccess()

        @Bean
        fun fakeAthenaWorkgroups() = FakeAthenaWorkgroups()

        @Bean
        @Primary
        fun testDataLakeService(
            appDatabaseService: AppDatabaseService,
            deployManifestService: DeployManifestService,
            jdbcTemplate: JdbcTemplate,
            eventPublisher: ApplicationEventPublisher,
            access: RecordingDataLakeAccess,
            workgroups: FakeAthenaWorkgroups,
            coordinator: kr.co.gscode.deployment.appdb.AppGrantCoordinator,
        ) = DataLakeService(
            appDatabaseService,
            deployManifestService,
            jdbcTemplate,
            eventPublisher,
            DataLakeService.Runtime(
                DataLakeProperties(roleArn = "arn:aws:iam::1:role/gscode-app-data", bucket = BUCKET, resultsBucket = RESULTS_BUCKET),
                "us-east-2",
                FakeAthenaTableCatalog(),
                access,
                workgroups,
            ),
            coordinator,
        )
    }

    private companion object {
        const val BUCKET = "gscode-data-1"
        const val RESULTS_BUCKET = "gscode-athena-results-1"
    }
}
