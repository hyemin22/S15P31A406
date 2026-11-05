package kr.co.gscode.deployment.approval

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbConfiguration
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.approval.service.AppDatabasePromoter
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.argocd.JobContainerState
import kr.co.gscode.deployment.datalake.DataLakeApprovalFlowTest
import kr.co.gscode.deployment.deploy.DevAppDatabaseFlowTest
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.service.DevAppDatabaseDeployer
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.MANIFEST_WITH_MIGRATE_ONLY
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.StageReport
import kr.co.gscode.deployment.jenkins.StageStatus
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseDataLake
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.manifest.Routing
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.releasetag.ReleaseImageTagService
import kr.co.gscode.deployment.releasetag.ReleaseImageTagger
import kr.co.gscode.deployment.releasetag.ReleaseTagOutcome
import kr.co.gscode.deployment.securityscan.SecurityScanTestData.passSecurityScan
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.hamcrest.Matchers.containsString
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 앱 DB를 쓰는 앱의 공개 승인 비동기 전환(ADR 0035 5·6절, S15P31A406-347)을 실제 PostgreSQL 16에서 봅니다.
 * 확인용 배포(테스트 DB)를 마친 뒤 공개 요청 → APR-03(202, PROMOTING) → 예약 → 잠금 → 공개 DB 만들기 → release 커밋 → 마이그레이션·재시작
 * → 주소 전환 → 잠금 해제·승인 순서와 마이그레이션 실패, 복제 실패(잠금 해제), 중단 복구를 확인합니다.
 *
 * 비동기 작업은 모았다가 테스트가 차례로 실행합니다. 복제는 PG 도구를 없는 경로로 두어 늘 실패하게 합니다(첫 공개는 복제하지 않음).
 * 운영처럼 Athena·오브젝트 스토리지 기능(ADR 0043)을 켜 둡니다. 전환이 트랜잭션 밖에서 데이터 소스를 읽는 경로도 지나가게 합니다(S15P31A406-483).
 */
@IntegrationTest
@Import(AppDatabasePromotionFlowTest.PromotionAppDbConfiguration::class, DataLakeApprovalFlowTest.DataLakeTestConfiguration::class)
class AppDatabasePromotionFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val appDatabaseRepository: AppDatabaseRepository,
    @Autowired private val deployer: DevAppDatabaseDeployer,
    @Autowired private val promoter: AppDatabasePromoter,
    @Autowired private val releaseImageTags: ReleaseImageTagService,
    @Autowired private val dataLakeAccess: DataLakeApprovalFlowTest.RecordingDataLakeAccess,
) {
    private val tasks = CopyOnWriteArrayList<Runnable>()
    private val taggedReleases = CopyOnWriteArrayList<Long>()
    private val originalTagger = releaseImageTags.tagger
    private var ownerId = 0L
    private var reviewerId = 0L
    private var projectId = 0L
    private var dataSourceId = 0L
    private val appJob: String
        get() = "notice-board-$projectId"

    @BeforeEach
    fun setUp() {
        store.reset()
        argoCd.reset()
        jenkins.reset()
        gitLab.reset()
        gitLab.addProject("gscode-apps/notice-board", listOf(branch("main", "2026-10-29T10:00:00+09:00", isDefault = true)))
        gitLab.putFile("gscode-apps/notice-board", "gscode.yaml", MANIFEST_WITH_MIGRATE_ONLY)
        store.enabled = true
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        tasks.clear()
        dataLakeAccess.policies.clear()
        deployer.dispatch = { tasks += it }
        promoter.dispatch = { tasks += it }
        taggedReleases.clear()
        releaseImageTags.tagger =
            ReleaseImageTagger { id, _, _ ->
                taggedReleases += id
                ReleaseTagOutcome.TAGGED
            }
        releaseImageTags.dispatch = { it.run() }
        promoter.pollInterval = Duration.ofMillis(10)
        promoter.stepTimeout = Duration.ofMillis(300)

        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('공지 게시판', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'notice-board', 'gscode-apps/notice-board')
                RETURNING app_id
                """.trimIndent(),
            )
        dataSourceId =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', NULL, '{PRIVATE_APP_TABLE}', '앱 전용 DB') RETURNING data_source_id",
            )
    }

    @AfterEach
    fun cleanUp() {
        deployer.dispatch = { it.run() }
        promoter.dispatch = { it.run() }
        releaseImageTags.tagger = originalTagger
        runCatching { appDatabaseService.deleteApp(projectId) }
        store.reset()
        argoCd.reset()
        jenkins.reset()
        gitLab.reset()
        listOf("notification", "app_database", "app_data_source", "publish_request_data_source", "publish_request", "app", "data_source")
            .forEach { jdbcTemplate.update("DELETE FROM $it") }
        listOf("template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `이미 DB를 쓰는 앱에서 앱 전용 DB 선택을 제거한 공개 승인은 ERR-ADB-14로 거절한다`() {
        deploySuccessfully()
        val request = requestPublish()
        jdbcTemplate.update("DELETE FROM publish_request_data_source WHERE publish_request_id=?", request)
        jdbcTemplate.passSecurityScan(request)
        mockMvc
            .post("/api/v1/approvals/$request/approve") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-ADB-14") }
            }
        assertEquals(
            "PENDING",
            jdbcTemplate.queryForObject("SELECT status::text FROM publish_request WHERE publish_request_id=?", String::class.java, request),
        )
    }

    @Test
    fun `승인하면 202로 전환을 시작하고, 새 공개 DB에 마이그레이션한 뒤 주소를 바꾸고 승인으로 끝낸다`() {
        val deployment = deploySuccessfully()
        val testDatabase = checkNotNull(appDatabaseRepository.findActive(projectId, AppDbEnv.DEV))
        val publishRequestId = requestPublish()

        approve(publishRequestId)
        assertEquals("PROMOTING", requestColumn(publishRequestId, "status::text"))
        assertEquals("RESERVE_SPACE", requestColumn(publishRequestId, "promotion_step::text"))
        assertEquals("DEVELOPING", appColumn("status::text"), "앱은 전환을 마칠 때 운영 중이 됩니다.")
        assertEquals(0, notificationCount(ownerId), "승인 알림은 전환을 마친 뒤 보냅니다.")
        assertEquals(emptyList(), taggedReleases, "공개 승인 이미지 태그는 전환을 마친 뒤 붙입니다.")
        // 전환 중에는 확인용 배포를 받지 않습니다.
        dev().andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-08") }
        }

        // release 커밋 뒤 마이그레이션 Job이 성공하고 새 pod가 Healthy입니다.
        rolloutAfterNextCommit(deployment, exitCode = 0, operation = "Succeeded", health = "Healthy")
        runTasks()

        assertEquals("APPROVED", requestColumn(publishRequestId, "status::text"))
        assertEquals("UNLOCK_WRITES", requestColumn(publishRequestId, "promotion_step::text"))
        assertNull(requestColumn(publishRequestId, "promotion_error"))
        assertEquals("OPERATING", appColumn("status::text"))
        val prod = assertNotNull(appDatabaseRepository.findActive(projectId, AppDbEnv.PROD))
        assertEquals(publishRequestId, prod.publishRequestId)
        assertEquals(1, databaseExists(prod.name))
        val release = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/${deployment.value}/values.yaml"]))
        assertEquals(prod.name, release.database?.name)
        assertEquals("prod", release.database?.env, "같은 이미지 pod를 공개 계정으로 다시 띄웁니다.")
        assertEquals(deployment.value, Routing.parse(store.files["apps/$appJob/routing.yaml"]).prod?.release)
        assertEquals(AppDatabaseStatus.DROPPED, appDatabaseRepository.get(testDatabase.id).status, "심사에 쓴 테스트 DB는 지웁니다.")
        assertEquals(0, databaseExists(testDatabase.name))
        assertEquals(1, notificationCount(ownerId))
        assertEquals(listOf(publishRequestId), taggedReleases, "승인한 산출물에 release-공개요청ID 태그를 붙입니다(S15P31A406-445).")
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.latestReview.status") { value("APPROVED") }
            jsonPath("$.data.pendingPublishRequest") { value(null) }
        }
    }

    @Test
    fun `앱 DB와 Athena 테이블을 함께 요청해도 전환을 마치고 공개 release에 앱 DB와 Athena 설정을 함께 적는다`() {
        val deployment = deploySuccessfully()
        val table =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', 'station_sales', '{READ}', '주유소 판매') RETURNING data_source_id",
            )
        val publishRequestId = requestPublish(table)

        approve(publishRequestId)
        rolloutAfterNextCommit(deployment, exitCode = 0, operation = "Succeeded", health = "Healthy")
        runTasks()

        assertEquals("APPROVED", requestColumn(publishRequestId, "status::text"))
        assertNull(requestColumn(publishRequestId, "promotion_error"))
        val prod = assertNotNull(appDatabaseRepository.findActive(projectId, AppDbEnv.PROD))
        val release = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/${deployment.value}/values.yaml"]))
        assertEquals(prod.name, release.database?.name)
        assertEquals(
            ReleaseDataLake("us-east-2", "gscode-app-$projectId", "gscode_data", "s3://gscode-athena-results-1/app-$projectId/"),
            release.dataLake,
        )
        assertTrue("table/gscode_data/station_sales" in assertNotNull(dataLakeAccess.policies[projectId]))
    }

    @Test
    fun `앱 전용 DB를 켠 앱의 공개 요청에서 앱 전용 DB를 빠뜨려도 요청에 넣어 승인 때 공개 DB로 전환한다`() {
        val deployment = deploySuccessfully()
        val table =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', 'station_sales', '{READ}', '주유소 판매') RETURNING data_source_id",
            )
        val publishRequestId = requestPublishWith(listOf(table))
        assertEquals(listOf(dataSourceId, table).sorted(), requestedDataSourceIds(publishRequestId), "앱 전용 DB를 채웁니다(S15P31A406-511).")

        approve(publishRequestId)
        rolloutAfterNextCommit(deployment, exitCode = 0, operation = "Succeeded", health = "Healthy")
        runTasks()

        assertEquals("APPROVED", requestColumn(publishRequestId, "status::text"))
        val release = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/${deployment.value}/values.yaml"]))
        assertEquals("prod", release.database?.env, "테스트 DB째 공개하지 않습니다.")
        assertNotNull(release.dataLake)
    }

    @Test
    fun `전환하지 않는 승인인데 공개할 release가 테스트 DB를 쓰면 배포 정의를 바꾸지 않고 409로 거절한다`() {
        deploySuccessfully()
        // 앱 전용 DB가 빠진 요청이 승인돼 앱의 데이터 소스에서도 빠진 상태입니다(S15P31A406-511 이전의 앱 29).
        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ? AND data_source_id = ?", projectId, dataSourceId)
        val publishRequestId = requestPublishWith(emptyList())
        assertEquals(emptyList(), requestedDataSourceIds(publishRequestId))
        val files = store.files.toMap()
        val commits = store.commits.size

        jdbcTemplate.passSecurityScan(publishRequestId)
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-ADB-14") }
            }

        assertEquals("PENDING", requestColumn(publishRequestId, "status::text"), "보완 요청으로 돌려보낼 수 있게 대기 그대로입니다.")
        assertEquals("DEVELOPING", appColumn("status::text"))
        assertEquals(files, store.files.toMap(), "공개 주소를 바꾸지 않습니다.")
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `같은 버전을 다시 승인하면 공개 DB를 새로 복제·교체하지 않고 지금 공개 DB와 release를 그대로 쓴다`() {
        val deployment = deploySuccessfully()
        val first = requestPublish()
        approve(first)
        rolloutAfterNextCommit(deployment, exitCode = 0, operation = "Succeeded", health = "Healthy")
        runTasks()
        assertEquals("APPROVED", requestColumn(first, "status::text"))
        val prod = checkNotNull(appDatabaseRepository.findActive(projectId, AppDbEnv.PROD))
        val files = store.files.toMap()
        val commits = store.commits.size
        val databases = appDatabaseCount()

        // 코드는 그대로 두고 공개 범위만 바꾸는 요청입니다(확인용 버전 = 공개된 버전).
        val second = requestPublish()
        mockMvc.get("/api/v1/approvals/$second") { auth(reviewerId) }.andExpect { jsonPath("$.data.sameVersion") { value(true) } }
        jdbcTemplate.passSecurityScan(second)
        mockMvc
            .post("/api/v1/approvals/$second/approve") {
                auth(reviewerId)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.status") { value("PROMOTING") }
            }

        assertTrue(tasks.isEmpty(), "공개 승인 전환을 시작하지 않습니다.")
        assertNull(requestColumn(second, "promotion_step::text"))
        assertEquals("OPERATING", appColumn("status::text"))
        assertEquals(prod.id, appDatabaseRepository.findActive(projectId, AppDbEnv.PROD)?.id, "지금 공개 DB를 그대로 씁니다.")
        assertEquals(1, databaseExists(prod.name))
        assertEquals(databases, appDatabaseCount(), "새 공개 DB를 만들지 않습니다.")
        assertTrue(writeGranted(), "쓰기를 잠그지 않습니다.")
        assertEquals(files, store.files.toMap(), "release와 주소는 그대로입니다.")
        assertEquals(commits, store.commits.size)
        assertEquals(2, notificationCount(ownerId), "승인 알림은 바로 보냅니다.")
    }

    @Test
    fun `마이그레이션이 실패하면 공개 pod와 확인용 배포를 그대로 두고 승인되었으나 거부됨으로 끝내고 알린다`() {
        val deployment = deploySuccessfully()
        val testDatabase = checkNotNull(appDatabaseRepository.findActive(projectId, AppDbEnv.DEV))
        val publishRequestId = requestPublish()
        approve(publishRequestId)

        val job = rolloutAfterNextCommit(deployment, exitCode = 1, operation = "Failed", health = "Healthy")
        argoCd.logs[job.podName] = "Migration V3__add_index.sql failed\nERROR: duplicate key value\npassword=hunter2-secret"
        runTasks()

        assertEquals("PROMOTION_FAILED", requestColumn(publishRequestId, "status::text"))
        assertEquals("MIGRATE", requestColumn(publishRequestId, "promotion_step::text"))
        assertEquals(emptyList(), taggedReleases, "전환이 실패한 요청에는 공개 승인 태그를 붙이지 않습니다.")
        val error = checkNotNull(requestColumn(publishRequestId, "promotion_error"))
        assertTrue(error.startsWith("마이그레이션(Flyway)이 새 공개 DB에서 실패했습니다(종료 코드 1)."), error)
        assertTrue("duplicate key value" in error)
        assertTrue("hunter2-secret" !in error, "로그의 비밀값은 가립니다.")
        assertEquals("DEVELOPING", appColumn("status::text"))

        // release는 테스트 DB로 되돌리고, 새 공개 DB는 지웁니다. 테스트 DB(확인용 배포)는 그대로입니다.
        val release = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/${deployment.value}/values.yaml"]))
        assertEquals(testDatabase.name, release.database?.name)
        assertEquals("dev", release.database?.env)
        assertNull(Routing.parse(store.files["apps/$appJob/routing.yaml"]).prod)
        assertEquals(AppDatabaseStatus.ACTIVE, appDatabaseRepository.get(testDatabase.id).status)
        val discarded = checkNotNull(appDatabaseRepository.findByPublishRequest(publishRequestId))
        assertEquals(AppDatabaseStatus.DROPPED, discarded.status)
        assertEquals(0, databaseExists(discarded.name))

        // 요청자(담당자)는 앱 상세, 승인자는 승인 상세로 가는 실패 알림을 받습니다.
        assertEquals(listOf("/apps/$projectId"), notificationUrls(ownerId))
        assertEquals(listOf("/approvals/$publishRequestId"), notificationUrls(reviewerId))
        assertEquals(
            "「공지 게시판」 승인되었으나 마이그레이션 실패로 거부됨",
            jdbcTemplate.queryForObject("SELECT title FROM notification WHERE recipient_id = ?", String::class.java, ownerId),
        )
        mockMvc.get("/api/v1/approvals/$publishRequestId") { auth(reviewerId) }.andExpect {
            jsonPath("$.data.status") { value("PROMOTION_FAILED") }
            jsonPath("$.data.promotionStep") { value("MIGRATE") }
            jsonPath("$.data.promotionError") { value(containsString("duplicate key value")) }
        }
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.latestReview.status") { value("PROMOTION_FAILED") }
            jsonPath("$.data.latestReview.promotionStep") { value("MIGRATE") }
        }
        mockMvc.get("/api/v1/publish-requests/$publishRequestId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.status") { value("PROMOTION_FAILED") }
        }
        // 고친 뒤 확인용 배포부터 다시 할 수 있습니다.
        dev().andExpect { status { isAccepted() } }
    }

    @Test
    fun `공개 DB가 있는 앱은 쓰기를 잠갔다가 복제가 실패하면 새 DB를 지우고 잠금을 푼다`() {
        deploySuccessfully()
        // 이전 버전이 쓰는 공개 DB를 둡니다(복제 없이 만들어 PG 도구가 필요 없음).
        val prod = appDatabaseService.reserve(projectId, AppDbEnv.PROD)
        appDatabaseService.build(prod.id)
        appDatabaseService.activate(prod.id)
        assertTrue(writeGranted(), "공개 DB에 쓸 수 있습니다.")

        val publishRequestId = requestPublish()
        approve(publishRequestId)
        runTasks()

        assertEquals("PROMOTION_FAILED", requestColumn(publishRequestId, "status::text"))
        assertEquals("CLONE", requestColumn(publishRequestId, "promotion_step::text"))
        assertEquals(AppDatabasePromoter.MESSAGE_CLONE_FAILED, requestColumn(publishRequestId, "promotion_error"))
        assertTrue(writeGranted(), "실패하면 쓰기 잠금을 풉니다.")
        assertEquals(AppDatabaseStatus.ACTIVE, appDatabaseRepository.get(prod.id).status, "공개 DB는 그대로입니다.")
        val discarded = checkNotNull(appDatabaseRepository.findByPublishRequest(publishRequestId))
        assertEquals(AppDatabaseStatus.DROPPED, discarded.status)
        assertEquals(0, databaseExists(discarded.name))
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.latestReview.status") { value("PROMOTION_FAILED") }
            jsonPath("$.data.latestReview.promotionStep") { value("CLONE") }
        }
    }

    @Test
    fun `다시 뜨면 주소 전환 전에 멈춘 전환은 실패로 끝내고, 전환 뒤면 이어서 승인으로 끝낸다`() {
        deploySuccessfully()
        val publishRequestId = requestPublish()
        approve(publishRequestId)
        tasks.clear() // 전환 작업을 시작하기 전에 멈춘 것으로 둡니다.

        // 복제 단계에서 멈춤: 예약한 DB를 지우고 실패로 끝냅니다.
        val reserved = appDatabaseService.reserve(projectId, AppDbEnv.PROD, publishRequestId = publishRequestId)
        jdbcTemplate.update("UPDATE publish_request SET promotion_step = 'CLONE' WHERE publish_request_id = ?", publishRequestId)
        promoter.recover()
        runTasks()
        assertEquals("PROMOTION_FAILED", requestColumn(publishRequestId, "status::text"))
        assertEquals(AppDatabasePromoter.MESSAGE_INTERRUPTED, requestColumn(publishRequestId, "promotion_error"))
        assertEquals(AppDatabaseStatus.DROPPED, appDatabaseRepository.get(reserved.id).status)

        // 주소 전환 단계에서 멈춤: 새 공개 DB를 쓰는 것으로 바꾸고 승인으로 끝냅니다.
        val next = requestPublish()
        approve(next)
        tasks.clear()
        val created = appDatabaseService.reserve(projectId, AppDbEnv.PROD, publishRequestId = next)
        appDatabaseService.build(created.id)
        jdbcTemplate.update("UPDATE publish_request SET promotion_step = 'SWITCH_ROUTE' WHERE publish_request_id = ?", next)
        promoter.recover()
        runTasks()
        assertEquals("APPROVED", requestColumn(next, "status::text"))
        assertEquals(AppDatabaseStatus.ACTIVE, appDatabaseRepository.get(created.id).status)
        assertEquals("OPERATING", appColumn("status::text"))
    }

    private fun deploySuccessfully(): DeploymentId {
        dev(appDatabase = true).andExpect { status { isAccepted() } }
        val id = checkNotNull(DeploymentId.parse(checkNotNull(appColumn("develop_deployment_id"))))
        buildSucceeded(id)
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", "commit-${store.commits.size + 1}", "Healthy")
        runTasks()
        val application = releaseApplication(id)
        val started = store.now.minusMinutes(1)
        argoCd.jobContainers["$application/${DeployManifestService.migrationJobName(application)}/migrate"] =
            JobContainerState("app-$projectId", "$application-migrate-dev", started, started.plusSeconds(2), 0)
        val head = checkNotNull(store.head)
        argoCd.applications[application] = ArgoApplication("Synced", head, "Healthy", "Succeeded", head)
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook(application)
        runTasks()
        assertEquals("SUCCEEDED", appColumn("develop_deploy_status::text"))
        return id
    }

    /** 다음 커밋(release의 database 바꾸기) 뒤에 마이그레이션 Job과 동기화 작업이 끝난 것으로 둡니다. 커밋 sha는 순번이라 미리 정할 수 있습니다. */
    private fun rolloutAfterNextCommit(
        id: DeploymentId,
        exitCode: Int,
        operation: String,
        health: String,
    ): JobContainerState {
        val next = "commit-${store.commits.size + 1}"
        val application = releaseApplication(id)
        val started = store.now.plusSeconds(1)
        val job = JobContainerState("app-$projectId", "$application-migrate-prod", started, started.plusSeconds(3), exitCode)
        argoCd.jobContainers["$application/${DeployManifestService.migrationJobName(application)}/migrate"] = job
        argoCd.applications[application] = ArgoApplication("Synced", next, health, operation, next)
        return job
    }

    private fun requestPublish(vararg extraDataSourceIds: Long): Long =
        requestPublishWith(
            listOf(dataSourceId) + extraDataSourceIds.toList(),
        )

    private fun requestPublishWith(ids: List<Long>): Long {
        val dataSourceIds = ids.joinToString()
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"imageName": "${image()}", "changeLog": "게시판 추가", "dataSourceIds": [$dataSourceIds], "accessScope": {"companyWide": true}}"""
            }.andExpect { status { isAccepted() } }
        return checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT max(publish_request_id) FROM publish_request WHERE app_id = ?",
                Long::class.java,
                projectId,
            ),
        )
    }

    private fun approve(publishRequestId: Long) {
        jdbcTemplate.passSecurityScan(publishRequestId)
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

    private fun dev(appDatabase: Boolean? = null) =
        mockMvc.post("/api/v1/projects/$projectId/deployments/dev") {
            auth(ownerId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"gitRef": "main"${appDatabase?.let { ", \"appDatabase\": $it" } ?: ""}}"""
        }

    private fun buildSucceeded(id: DeploymentId) {
        jenkins.putRun(
            appJob,
            id.value,
            PipelineRun(
                status = PipelineStatus.SUCCEEDED,
                buildNumber = 1,
                report =
                    PipelineReport(
                        imageName = image(),
                        stages = listOf("Verify", "Build", "Test", "Push Image").map { StageReport(it, StageStatus.SUCCESS, 1000) },
                    ),
            ),
        )
        mockMvc
            .post("/api/v1/webhooks/jenkins") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"requestId": "${id.value}", "projectId": $projectId, "result": "SUCCESS", "buildNumber": 1, "imageName": "${image()}"}"""
            }.andExpect { status { isNoContent() } }
    }

    private fun argoWebhook(application: String) {
        mockMvc
            .post("/api/v1/webhooks/argocd") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, "test-argocd-webhook-token")
                contentType = MediaType.APPLICATION_JSON
                content = """{"application": "$application", "project": "gscode-apps", "revision": "x"}"""
            }.andExpect { status { isNoContent() } }
    }

    /** 모은 비동기 작업을 차례로 실행합니다. 작업이 새 작업을 넣으면 그것도 실행합니다. */
    private fun runTasks() {
        while (tasks.isNotEmpty()) tasks.removeAt(0).run()
    }

    private fun MockHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    /** 공개 제한 계정이 쓰기 묶음 역할에 들어 있는지(쓰기 잠금이 풀렸는지)입니다. */
    private fun writeGranted(): Boolean =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                SELECT count(*) FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.roleid JOIN pg_roles u ON u.oid = m.member
                WHERE r.rolname = ? AND u.rolname = ?
                """.trimIndent(),
                Int::class.java,
                AppDbNames.writeRole(projectId, AppDbEnv.PROD),
                AppDbNames.role(projectId, AppDbEnv.PROD, AppDbAccount.RW),
            ),
        ) == 1

    private fun releaseApplication(id: DeploymentId): String =
        AppDirectory(checkNotNull(appRepository.findById(projectId).orElse(null))).releaseApplication(id.value)

    private fun image() = "registry.example.com/apps/notice-board-$projectId@sha256:${"a".repeat(64)}"

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun requestColumn(
        publishRequestId: Long,
        column: String,
    ): String? =
        jdbcTemplate.queryForObject(
            "SELECT $column FROM publish_request WHERE publish_request_id = ?",
            String::class.java,
            publishRequestId,
        )

    private fun requestedDataSourceIds(publishRequestId: Long): List<Long> =
        jdbcTemplate
            .queryForList(
                "SELECT data_source_id FROM publish_request_data_source WHERE publish_request_id = ? ORDER BY data_source_id",
                Long::class.java,
                publishRequestId,
            ).map { checkNotNull(it) }

    private fun appDatabaseCount(): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM app_database WHERE app_id = ?", Int::class.java, projectId))

    private fun notificationCount(memberId: Long): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE recipient_id = ?", Int::class.java, memberId))

    private fun notificationUrls(memberId: Long): List<String?> =
        jdbcTemplate.queryForList(
            "SELECT url FROM notification WHERE recipient_id = ? ORDER BY notification_id",
            String::class.java,
            memberId,
        )

    private fun databaseExists(name: String): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM pg_database WHERE datname = ?", Int::class.java, name))

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                "VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$role') RETURNING member_id",
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /**
     * 앱 DB 제공 모듈을 켜서 테스트 컨테이너 PostgreSQL에 비밀번호 경로로 연결합니다([DevAppDatabaseFlowTest.EnabledAppDbConfiguration]과 같음).
     * PG 도구는 없는 경로로 두어 복제가 늘 실패하게 합니다.
     */
    @TestConfiguration(proxyBeanMethods = false)
    class PromotionAppDbConfiguration {
        @Bean
        fun promotionFreeStorage() = DevAppDatabaseFlowTest.TestFreeStorage()

        @Bean
        fun promotionWorkloadAccess() = DevAppDatabaseFlowTest.RecordingWorkloadAccess()

        @Bean
        @Primary
        fun promotionAppDatabaseService(
            jdbcTemplate: JdbcTemplate,
            transactionManager: PlatformTransactionManager,
            postgres: PostgreSQLContainer,
            repository: AppDatabaseRepository,
            promotionFreeStorage: DevAppDatabaseFlowTest.TestFreeStorage,
            promotionWorkloadAccess: DevAppDatabaseFlowTest.RecordingWorkloadAccess,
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
                    pgBin = "/nonexistent-pg-bin",
                    writeDrainTimeout = Duration.ofMillis(500),
                    toolTimeout = Duration.ofSeconds(30),
                )
            val transactions = TransactionTemplate(transactionManager)
            val runtime =
                AppDbConfiguration.runtime(
                    properties,
                    repository,
                    jdbcTemplate,
                    transactions,
                    JsonMapper.builder().build(),
                    freeStorage = promotionFreeStorage,
                    workloadAccess = promotionWorkloadAccess,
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
}
