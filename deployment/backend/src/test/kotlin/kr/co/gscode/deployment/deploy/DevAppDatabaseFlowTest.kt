package kr.co.gscode.deployment.deploy

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbConfiguration
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.AppDbWorkloadAccess
import kr.co.gscode.deployment.appdb.FreeStorageProbe
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.argocd.JobContainerState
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
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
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
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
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
 * 확인용 배포에 테스트 DB를 연결하는 흐름(ADR 0035 3·6·11·13·14절, S15P31A406-346)을 실제 PostgreSQL 16에서 봅니다.
 * DEP-01 `appDatabase` → HOOK-01(반영 중, 테스트 DB 단계 시작) → app.yaml 커밋 → 라우팅 대기 → 역할·접속 수단 → 테스트 DB → release 커밋 →
 * HOOK-04(반영 성공·실패) → 테스트 DB 바꾸기·버리기 순서와 DEP-06·09, PROJ-02 표시를 확인합니다.
 *
 * 앱 DB 제공 모듈은 켜서(비밀번호 경로, 로컬 E2E와 같음) 테스트 컨테이너의 PostgreSQL에 실제로 DB와 역할을 만듭니다.
 * 비동기 작업은 [DevAppDatabaseDeployer.dispatch]로 모았다가 테스트가 차례로 실행합니다. 첫 공개 전이라 복제가 없어 PG 도구가 필요 없습니다.
 */
@IntegrationTest
@Import(DevAppDatabaseFlowTest.EnabledAppDbConfiguration::class)
class DevAppDatabaseFlowTest(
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
    @Autowired private val freeStorage: TestFreeStorage,
    @Autowired private val workloadAccess: RecordingWorkloadAccess,
) {
    private val tasks = CopyOnWriteArrayList<Runnable>()
    private var ownerId = 0L
    private var projectId = 0L
    private var staticProjectId = 0L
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
        gitLab.addProject("gscode-apps/notice-static", listOf(branch("main", "2026-10-29T10:00:00+09:00", isDefault = true)))
        store.enabled = true
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        freeStorage.bytes = null
        workloadAccess.granted.clear()
        tasks.clear()
        deployer.dispatch = { tasks += it }
        deployer.routingTimeout = Duration.ofSeconds(2)
        deployer.routingPollInterval = Duration.ofMillis(50)

        ownerId =
            queryForId(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                    "VALUES ('owner', 'sso-owner', 'EMP-owner', 'owner@example.com', 'DEVELOPER') RETURNING member_id",
            )
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId = insertApp("공지 게시판", "FE_BE", "notice-board", templateId)
        staticProjectId = insertApp("공지 정적", "STATIC_WEBSITE", "notice-static", templateId)
        dataSourceId =
            queryForId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', NULL, '{PRIVATE_APP_TABLE}', '앱 전용 DB') RETURNING data_source_id",
            )
    }

    @AfterEach
    fun cleanUp() {
        deployer.dispatch = { it.run() }
        listOf(projectId, staticProjectId).forEach { runCatching { appDatabaseService.deleteApp(it) } }
        store.reset()
        argoCd.reset()
        jenkins.reset()
        gitLab.reset()
        listOf(
            "notification",
            "app_database",
            "app_data_source",
            "publish_request_data_source",
            "publish_request",
            "app",
            "data_source",
            "template",
            "member",
        ).forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `처음 켜면 app_yaml을 먼저 커밋하고 라우팅을 기다린 뒤 테스트 DB를 만들어 release에 적는다`() {
        val id = requestDev(appDatabase = true)
        assertEquals(1, appDataSourceRows(granted = false), "「앱 전용 DB」를 granted_at 없이 넣습니다.")

        buildSucceeded(id)
        assertEquals("DEPLOYING", appColumn("develop_deploy_status::text"))
        assertEquals("PREPARE_APP", appColumn("develop_deploy_db_step::text"))
        assertTrue(store.commits.isEmpty(), "웹훅은 커밋하지 않고 바로 응답합니다.")
        // 반영 판정 중에 다른 Application 알림이 와도 release를 커밋하기 전이면 끝내지 않습니다.
        argoWebhook("$appJob-routing")
        assertEquals("DEPLOYING", appColumn("develop_deploy_status::text"))

        // 라우팅 Application이 app.yaml 커밋을 반영했다고 둡니다(ServiceAccount가 생김).
        routingReadyAfterNextCommit()
        runTasks()

        assertEquals(listOf("deploy: $appJob 앱 DB 켜기", "deploy: $appJob 개발 배포 ${id.value}"), store.commits.map { it.message })
        assertEquals(listOf("apps/$appJob/app.yaml"), store.commits[0].paths.toList(), "커밋 순서 1: app.yaml만 먼저 커밋합니다.")
        assertTrue(checkNotNull(store.files["apps/$appJob/app.yaml"]).contains("appDatabase: true"))
        assertEquals(listOf(projectId), workloadAccess.granted, "release 커밋 전에 pod 접속 수단을 만듭니다.")
        val database = assertNotNull(appDatabaseRepository.findByDeployment(id.value, AppDbEnv.DEV))
        assertEquals(AppDatabaseStatus.CREATING, database.status)
        val release = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/${id.value}/values.yaml"]))
        assertEquals(database.name, release.database?.name)
        assertEquals("dev", release.database?.env)
        assertEquals("MIGRATE", appColumn("develop_deploy_db_step::text"))
        assertEquals(image("a"), appColumn("develop_image_name"))
        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("IN_PROGRESS") }
            jsonPath("$.data.database.step") { value("MIGRATE") }
            jsonPath("$.data.database.status") { value("IN_PROGRESS") }
            jsonPath("$.data.stages[4].key") { value("APP_DATABASE") }
            jsonPath("$.data.stages[5].key") { value("DEPLOY_DEV") }
        }

        // 마이그레이션 Job이 45초 걸렸고 새 pod가 Healthy입니다.
        migrationJob(id, exitCode = 0, seconds = 45)
        reflect(id, health = "Healthy")
        assertEquals("SUCCEEDED", appColumn("develop_deploy_status::text"))
        runTasks()

        val active = appDatabaseRepository.get(database.id)
        assertEquals(AppDatabaseStatus.ACTIVE, active.status)
        assertEquals(45_000, active.migrationDurationMs)
        assertEquals("ACTIVATE", appColumn("develop_deploy_db_step::text"))
        val warning = "마이그레이션이 테스트 DB에서 45초 걸렸습니다. 공개 승인 때 그동안 공개 앱의 저장이 막힙니다."
        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("SUCCEEDED") }
            jsonPath("$.data.database.status") { value("SUCCESS") }
            jsonPath("$.data.database.migrationDurationMs") { value(45_000) }
            jsonPath("$.data.database.migrationWarning") { value(warning) }
        }
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.appDatabase.enabled") { value(true) }
            jsonPath("$.data.appDatabase.publicDatabase") { value(false) }
            jsonPath("$.data.appDatabase.migrationWarning") { value(warning) }
        }
    }

    @Test
    fun `다음 확인용 배포는 app_yaml을 다시 커밋하지 않고 새 테스트 DB로 바꾼 뒤 이전 테스트 DB를 지운다`() {
        val first = deploySuccessfully()
        val previous = checkNotNull(appDatabaseRepository.findByDeployment(first.value, AppDbEnv.DEV))
        val before = store.commits.size

        // 파라미터 없이 요청해도 켜진 채입니다.
        val second = requestDev()
        buildSucceeded(second)
        runTasks()
        assertEquals(listOf("deploy: $appJob 개발 배포 ${second.value}"), store.commits.drop(before).map { it.message })
        migrationJob(second, exitCode = 0, seconds = 3)
        reflect(second, health = "Healthy")
        runTasks()

        val next = checkNotNull(appDatabaseRepository.findByDeployment(second.value, AppDbEnv.DEV))
        assertEquals(AppDatabaseStatus.ACTIVE, next.status)
        assertEquals(AppDatabaseStatus.DROPPED, appDatabaseRepository.get(previous.id).status, "이전 테스트 DB는 백업 없이 지웁니다.")
        assertNull(appDatabaseRepository.get(previous.id).backupKey)
        assertEquals(0, databaseExists(previous.name))
        pipeline(second).andExpect { jsonPath("$.data.database.migrationWarning") { value(null) } }
    }

    @Test
    fun `마이그레이션이 실패하면 새 테스트 DB를 버리고 로그 끝부분을 실패 사유로 남긴다`() {
        val id = requestDev(appDatabase = true)
        buildSucceeded(id)
        routingReadyAfterNextCommit()
        runTasks()
        val database = checkNotNull(appDatabaseRepository.findByDeployment(id.value, AppDbEnv.DEV))

        val job = migrationJob(id, exitCode = 1, seconds = 4)
        argoCd.logs[job.podName] = "Migration V2__add_column.sql failed\nERROR: column \"title\" does not exist\npassword=hunter2-secret"
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(id)] = ArgoApplication("OutOfSync", head, "Missing", "Failed", head)
        argoWebhook(releaseApplication(id))
        assertEquals("FAILED", appColumn("develop_deploy_status::text"), "PreSync 마이그레이션 실패는 유예 없이 실패입니다.")
        runTasks()

        assertEquals(AppDatabaseStatus.DROPPED, appDatabaseRepository.get(database.id).status)
        assertEquals(0, databaseExists(database.name))
        assertEquals("MIGRATE", appColumn("develop_deploy_db_step::text"))
        val error = checkNotNull(appColumn("develop_deploy_error"))
        assertTrue(error.startsWith("마이그레이션(Flyway)이 테스트 DB에서 실패했습니다(종료 코드 1)."), error)
        assertTrue("column \"title\" does not exist" in error)
        assertTrue("hunter2-secret" !in error, "로그의 비밀값은 가립니다.")
        // 이전 확인용 release가 없으므로 실패한 release만 지우고 개발 주소를 비웁니다(지운 DB를 향한 Job이 다시 뜨지 않음, S15P31A406-390).
        assertEquals("deploy: $appJob 개발 배포 실패 되돌리기 ${id.value}", store.commits.last().message)
        assertEquals("", store.files["apps/$appJob/routing.yaml"])
        assertTrue(store.files.keys.none { it.startsWith("apps/$appJob/releases/") })
        assertNull(appColumn("develop_image_name"))
        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.platformFailure") { value(false) }
            jsonPath("$.data.database.status") { value("FAILURE") }
        }
        mockMvc.get("/api/v1/deployments/${id.value}/failure") { auth(ownerId) }.andExpect {
            jsonPath("$.data.failures[0].title") { value("테스트 DB에서 마이그레이션이 실패했습니다.") }
            jsonPath("$.data.failures[0].detail") { value(containsString("does not exist")) }
            jsonPath("$.data.failures[0].fixRequest") { value(containsString("Flyway SQL")) }
        }
        // 실패로 끝낸 앱 DB 배포는 나중에 반영돼도 성공으로 바로잡지 않습니다(테스트 DB를 지웠음).
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook("$appJob-routing")
        assertEquals("FAILED", appColumn("develop_deploy_status::text"))
    }

    @Test
    fun `마이그레이션이 제한 시간 안에 끝나지 않으면 이전 확인용 release로 되돌리고 도는 Job의 로그를 사유로 남긴다`() {
        val first = deploySuccessfully()
        val previous = checkNotNull(appDatabaseRepository.findByDeployment(first.value, AppDbEnv.DEV))
        val firstRelease = checkNotNull(store.files["apps/$appJob/releases/${first.value}/values.yaml"])

        // 커밋한 지 22분(Job 제한 600초 + 여유)이 지나도록 Argo CD가 Job을 다시 띄우며 동기화 작업을 끝내지 못합니다(운영 2026-10-30).
        store.now = OffsetDateTime.now().minusMinutes(30)
        val second = requestDev()
        buildSucceeded(second)
        runTasks()
        val database = checkNotNull(appDatabaseRepository.findByDeployment(second.value, AppDbEnv.DEV))
        assertNull(store.files["apps/$appJob/releases/${first.value}/values.yaml"], "새 release 커밋이 이전 개발 release를 지웠습니다.")
        val application = releaseApplication(second)
        val started = OffsetDateTime.now().minusMinutes(1)
        val running = JobContainerState("app-$projectId", "$application-migrate-x2", started, null, null)
        argoCd.jobContainers["$application/${DeployManifestService.migrationJobName(application)}/migrate"] = running
        argoCd.logs[running.podName] = "Tomcat started on port 8080 (http)\nStarted Application in 9.1 seconds"
        val head = checkNotNull(store.head)
        argoCd.applications[application] = ArgoApplication("OutOfSync", head, "Missing", "Running", head)
        argoWebhook(application)
        assertEquals("FAILED", appColumn("develop_deploy_status::text"))
        runTasks()

        val error = checkNotNull(appColumn("develop_deploy_error"))
        assertTrue(error.startsWith(DevAppDatabaseDeployer.MESSAGE_MIGRATION_TIMEOUT), error)
        assertTrue("Tomcat started on port 8080" in error)
        assertEquals("MIGRATE", appColumn("develop_deploy_db_step::text"))
        // 개발 주소는 이전 release(이전 테스트 DB)로 돌아가고, 실패한 release는 지워집니다.
        assertEquals("deploy: $appJob 개발 배포 실패 되돌리기 ${second.value}", store.commits.last().message)
        assertEquals("dev:\n  release: ${first.value}\n", store.files["apps/$appJob/routing.yaml"])
        assertEquals(firstRelease, store.files["apps/$appJob/releases/${first.value}/values.yaml"])
        assertNull(store.files["apps/$appJob/releases/${second.value}/values.yaml"])
        assertEquals(image("a"), appColumn("develop_image_name"))
        assertEquals(AppDatabaseStatus.DROPPED, appDatabaseRepository.get(database.id).status)
        assertEquals(AppDatabaseStatus.ACTIVE, appDatabaseRepository.get(previous.id).status, "이전 테스트 DB는 그대로 씁니다.")
        pipeline(second).andExpect {
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.database.status") { value("FAILURE") }
        }
        mockMvc.get("/api/v1/deployments/${second.value}/failure") { auth(ownerId) }.andExpect {
            jsonPath("$.data.failures[0].title") { value("테스트 DB에서 마이그레이션이 실패했습니다.") }
        }
    }

    @Test
    fun `gscode_yaml에 마이그레이션 전용 실행 표시가 없으면 앱 DB를 켠 확인용 배포를 거절한다`() {
        gitLab.putFile("gscode-apps/notice-board", "gscode.yaml", "type: fullstack\ndata: []\n")
        dev(appDatabase = true).andExpect { error(409, "ERR-ADB-13") }
        assertEquals(0, appDataSourceRows(granted = false), "거절하면 켜는 요청도 되돌려집니다.")
        assertNull(appColumn("develop_deployment_id"))

        // 이미 켠 앱도 표시가 없어진 커밋은 받지 않고, 끄면 받습니다.
        gitLab.putFile("gscode-apps/notice-board", "gscode.yaml", MANIFEST_WITH_MIGRATE_ONLY)
        requestDev(appDatabase = true)
        gitLab.files.clear()
        dev(appDatabase = null).andExpect { error(409, "ERR-ADB-13") }
        requestDev(appDatabase = false)
        assertEquals(0, appDataSourceRows(granted = false))
    }

    @Test
    fun `앱 DB 공간이 모자라면 요청 단계에서 거절하고, 빌드 사이에 모자라지면 테스트 DB 단계에서 실패로 끝낸다`() {
        // 1차 차단: Jenkins를 실행하기 전에 ERR-ADB-01이고, 켜는 요청도 되돌려집니다.
        freeStorage.bytes = 1L
        dev(appDatabase = true).andExpect { error(409, "ERR-ADB-01") }
        assertTrue(jenkins.triggered.isEmpty())
        assertEquals(0, appDataSourceRows(granted = false))

        // 2차 차단: 요청 때는 남았지만 테스트 DB를 만들기 직전에 모자랍니다.
        freeStorage.bytes = null
        val id = requestDev(appDatabase = true)
        buildSucceeded(id)
        routingReadyAfterNextCommit()
        freeStorage.bytes = 1L
        runTasks()

        assertEquals("FAILED", appColumn("develop_deploy_status::text"))
        assertEquals("CREATE_DATABASE", appColumn("develop_deploy_db_step::text"))
        assertTrue(checkNotNull(appColumn("develop_deploy_error")).contains("ERR-ADB-01"))
        assertNull(appDatabaseRepository.findByDeployment(id.value, AppDbEnv.DEV), "예약하지 못했으므로 행도 없습니다.")
        assertEquals(1, store.commits.size, "release는 커밋하지 않습니다(app.yaml만).")
        pipeline(id).andExpect {
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.failedStage") { value("App Database") }
            jsonPath("$.data.platformFailure") { value(true) }
            jsonPath("$.data.database.step") { value("CREATE_DATABASE") }
            jsonPath("$.data.stages[*].key") { value(not(org.hamcrest.Matchers.hasItem("PLATFORM"))) }
        }
        mockMvc.get("/api/v1/deployments/${id.value}/failure") { auth(ownerId) }.andExpect {
            jsonPath("$.data.failures[0].title") { value("앱 DB 공간이 부족해 테스트 DB를 만들지 못했습니다.") }
            jsonPath("$.data.failures[0].fixRequest") { value(containsString("코드를 고치지 마")) }
        }
    }

    @Test
    fun `앱 전용 DB가 든 공개 요청은 앱 DB 공간이 모자라면 요청 단계에서 거절한다`() {
        deploySuccessfully()
        freeStorage.bytes = 1L

        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"imageName": "${image(
                        "a",
                    )}", "changeLog": "게시판 추가", "dataSourceIds": [$dataSourceId], "accessScope": {"companyWide": true}}"""
            }.andExpect { error(409, "ERR-ADB-01") }
        assertEquals(0, checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM publish_request", Int::class.java)))

        // 앱 전용 DB를 켠 앱은 빼도 요청에 넣으므로(S15P31A406-511) 같이 거절합니다.
        val withoutAppDatabase =
            """{"imageName": "${image("a")}", "changeLog": "게시판 추가", "dataSourceIds": [], "accessScope": {"companyWide": true}}"""
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content = withoutAppDatabase
            }.andExpect { error(409, "ERR-ADB-01") }

        // 공간이 생기면 받고, 요청에 앱 전용 DB가 들어 있습니다.
        freeStorage.bytes = null
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content = withoutAppDatabase
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.dataSourceIds[0]") { value(dataSourceId) }
            }
    }

    @Test
    fun `라우팅이 시간 안에 반영되지 않으면 앱 DB 준비 단계에서 실패로 끝내고 DB를 만들지 않는다`() {
        val id = requestDev(appDatabase = true)
        buildSucceeded(id)

        runTasks()

        assertEquals("FAILED", appColumn("develop_deploy_status::text"))
        assertEquals("PREPARE_APP", appColumn("develop_deploy_db_step::text"))
        assertEquals(DevAppDatabaseDeployer.MESSAGE_ROUTING_TIMEOUT, appColumn("develop_deploy_error"))
        assertTrue(workloadAccess.granted.isEmpty())
        assertNull(appDatabaseRepository.findByDeployment(id.value, AppDbEnv.DEV))
    }

    @Test
    fun `테스트 DB를 준비하는 동안 새 배포를 요청하면 앞 배포는 멈추고 아무것도 만들지 않는다`() {
        val first = requestDev(appDatabase = true)
        buildSucceeded(first)
        requestDev()
        routingReadyAfterNextCommit()

        runTasks()

        assertTrue(store.commits.isEmpty())
        assertNull(appDatabaseRepository.findByDeployment(first.value, AppDbEnv.DEV))
    }

    @Test
    fun `앱 타입과 공개 DB에 따라 켜고 끄기를 거절한다`() {
        dev(appDatabase = true, project = staticProjectId).andExpect { error(409, "ERR-ADB-09") }

        // 공개 DB가 없으면 끌 수 있고, 데이터 소스에서 빠집니다.
        requestDev(appDatabase = true)
        assertEquals(1, appDataSourceRows(granted = false))
        requestDev(appDatabase = false)
        assertEquals(0, appDataSourceRows(granted = false))

        // 공개 요청이 승인돼 granted_at이 있으면(공개 DB가 있음) 끌 수 없습니다.
        jdbcTemplate.update(
            "INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, now())",
            projectId,
            dataSourceId,
        )
        dev(appDatabase = false).andExpect { error(409, "ERR-ADB-10") }
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.appDatabase.enabled") { value(true) }
            jsonPath("$.data.appDatabase.publicDatabase") { value(true) }
        }
        mockMvc.get("/api/v1/projects/$staticProjectId") { auth(ownerId) }.andExpect { jsonPath("$.data.appDatabase") { value(null) } }
    }

    private fun deploySuccessfully(): DeploymentId {
        val id = requestDev(appDatabase = true)
        buildSucceeded(id)
        routingReadyAfterNextCommit()
        runTasks()
        migrationJob(id, exitCode = 0, seconds = 2)
        reflect(id, health = "Healthy")
        runTasks()
        return id
    }

    /** 모은 비동기 작업을 차례로 실행합니다. 작업이 새 작업을 넣으면 그것도 실행합니다. */
    private fun runTasks() {
        while (tasks.isNotEmpty()) tasks.removeAt(0).run()
    }

    /** 다음 커밋(app.yaml)을 라우팅 Application이 반영해 Synced·Healthy인 것으로 둡니다. 커밋 sha는 순번이라 미리 정할 수 있습니다. */
    private fun routingReadyAfterNextCommit() {
        val next = "commit-${store.commits.size + 1}"
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", next, "Healthy")
    }

    private fun reflect(
        id: DeploymentId,
        health: String,
    ) {
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, health, "Succeeded", head)
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook(releaseApplication(id))
    }

    private fun migrationJob(
        id: DeploymentId,
        exitCode: Int,
        seconds: Long,
    ): JobContainerState {
        val application = releaseApplication(id)
        val started = OffsetDateTime.parse("2026-10-29T10:00:00+09:00")
        val state = JobContainerState("app-$projectId", "$application-migrate-x1", started, started.plusSeconds(seconds), exitCode)
        argoCd.jobContainers["$application/${DeployManifestService.migrationJobName(application)}/migrate"] = state
        return state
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
                        imageName = image("a"),
                        stages = listOf("Verify", "Build", "Test", "Push Image").map { StageReport(it, StageStatus.SUCCESS, 1000) },
                    ),
            ),
        )
        mockMvc
            .post("/api/v1/webhooks/jenkins") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"requestId": "${id.value}", "projectId": $projectId, "result": "SUCCESS", "buildNumber": 1, "imageName": "${image(
                        "a",
                    )}"}"""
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

    private fun requestDev(appDatabase: Boolean? = null): DeploymentId {
        dev(appDatabase).andExpect { status { isAccepted() } }
        return checkNotNull(DeploymentId.parse(checkNotNull(appColumn("develop_deployment_id"))))
    }

    private fun dev(
        appDatabase: Boolean?,
        project: Long = projectId,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$project/deployments/dev") {
            auth(ownerId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"gitRef": "main"${appDatabase?.let { ", \"appDatabase\": $it" } ?: ""}}"""
        }

    private fun pipeline(id: DeploymentId): ResultActionsDsl = mockMvc.get("/api/v1/deployments/${id.value}/pipeline") { auth(ownerId) }

    private fun MockHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun releaseApplication(id: DeploymentId): String =
        AppDirectory(checkNotNull(appRepository.findById(projectId).orElse(null))).releaseApplication(id.value)

    private fun image(digestFill: String) = "registry.example.com/apps/notice-board-$projectId@sha256:${digestFill.repeat(64)}"

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun appDataSourceRows(granted: Boolean): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM app_data_source WHERE app_id = ? AND data_source_id = ? AND (granted_at IS NOT NULL) = ?",
                Int::class.java,
                projectId,
                dataSourceId,
                granted,
            ),
        )

    private fun databaseExists(name: String): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM pg_database WHERE datname = ?", Int::class.java, name))

    private fun insertApp(
        name: String,
        type: String,
        domain: String,
        templateId: Long,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
            VALUES ('$name', '$type', 'DASHBOARD', $ownerId, $templateId, '$domain', 'gscode-apps/$domain')
            RETURNING app_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    /** 테스트가 바꾸는 RDS 남은 공간입니다. null이면 재지 않습니다(로컬과 같음). */
    class TestFreeStorage : FreeStorageProbe {
        @Volatile
        var bytes: Long? = null

        override fun freeBytes(): Long? = bytes
    }

    /** 운영 Pod Identity·로컬 Secret 대신 접속 수단을 만든 앱을 기록합니다. */
    class RecordingWorkloadAccess : AppDbWorkloadAccess {
        val granted = CopyOnWriteArrayList<Long>()

        override fun grant(appId: Long) {
            if (appId !in granted) granted += appId
        }

        override fun revoke(appId: Long) = Unit
    }

    /** 앱 DB 제공 모듈을 켜서 테스트 컨테이너 PostgreSQL에 비밀번호 경로로 연결합니다. DB 제공 계정은 DB 변경 0010 「운영 계정 SQL」의 로컬판입니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class EnabledAppDbConfiguration {
        @Bean
        fun testFreeStorage() = TestFreeStorage()

        @Bean
        fun recordingWorkloadAccess() = RecordingWorkloadAccess()

        @Bean
        @Primary
        fun enabledAppDatabaseService(
            jdbcTemplate: JdbcTemplate,
            transactionManager: PlatformTransactionManager,
            postgres: PostgreSQLContainer,
            repository: AppDatabaseRepository,
            freeStorage: TestFreeStorage,
            workloadAccess: RecordingWorkloadAccess,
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
                    writeDrainTimeout = Duration.ofMillis(500),
                    toolTimeout = Duration.ofMinutes(2),
                )
            val transactions = TransactionTemplate(transactionManager)
            val runtime =
                AppDbConfiguration.runtime(
                    properties,
                    repository,
                    jdbcTemplate,
                    transactions,
                    JsonMapper.builder().build(),
                    freeStorage = freeStorage,
                    workloadAccess = workloadAccess,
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
