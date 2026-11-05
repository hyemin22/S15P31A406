package kr.co.gscode.deployment.deploy

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appenv.FakeAppEnvStore
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.service.DevDeployStatusService
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.jenkins.BuildLog
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.StageReport
import kr.co.gscode.deployment.jenkins.StageStatus
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 최근 확인용 배포 상태(app.develop_deploy_status) 통합 테스트입니다. 배포 요청(DEP-01) → Jenkins 웹훅(HOOK-01) → Argo CD 웹훅(HOOK-04)으로
 * 빌드 중 → 반영 중 → 성공·실패가 되는지, 배포 취소(DEP-16)와 빌드 로그(DEP-10)를 봅니다.
 * 요청마다 커밋된 DB 값을 읽으려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class DevDeployStatusFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val appEnv: FakeAppEnvStore,
    @Autowired private val devDeployStatusService: DevDeployStatusService,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private val appJob: String
        get() = "oil-stock-$projectId"

    @BeforeEach
    fun setUp() {
        store.reset()
        argoCd.reset()
        jenkins.reset()
        gitLab.reset()
        gitLab.addProject("gscode-apps/oil-stock", listOf(branch("main", "2026-10-19T10:00:00+09:00", isDefault = true)))
        store.enabled = true
        // 반영 판정은 실제 시계로 커밋 뒤 10분을 재므로, 커밋 시각을 지금으로 둡니다.
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url)
                VALUES ('유류 재고 대시보드', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'gscode-apps/oil-stock')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        store.reset()
        argoCd.reset()
        jenkins.reset()
        gitLab.reset()
        appEnv.reset()
        listOf("notification", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `확인용 배포를 요청하면 빌드 중으로 기록하고 상세와 대시보드가 최근 배포를 보여 준다`() {
        assertNull(appColumn("develop_deploy_status::text"))
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect { jsonPath("$.data.latestDevDeployment") { value(null) } }

        val id = requestDev()

        assertEquals("BUILDING", status())
        assertEquals(id.value, appColumn("develop_deployment_id"))
        mockMvc.get("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.latestDevDeployment.deploymentId") { value(id.value) }
            jsonPath("$.data.latestDevDeployment.status") { value("BUILDING") }
        }
        mockMvc.get("/api/v1/dashboard/me") { auth(ownerId) }.andExpect {
            jsonPath("$.data.projects[0].latestDevDeployment.deploymentId") { value(id.value) }
            jsonPath("$.data.projects[0].latestDevDeployment.status") { value("BUILDING") }
        }
        // 화면이 다시 읽어도 Jenkins를 부르지 않습니다.
        assertTrue(jenkins.canceled.isEmpty())
    }

    @Test
    fun `빌드가 실패하면 실패, 중단되면 취소다`() {
        val failed = requestDev()
        jenkinsWebhook(failed, "FAILURE").andExpect { status { isNoContent() } }
        assertEquals("FAILED", status())

        val aborted = requestDev()
        jenkinsWebhook(aborted, "ABORTED").andExpect { status { isNoContent() } }
        assertEquals("CANCELED", status())
    }

    @Test
    fun `빌드가 성공하면 배포 정의를 커밋하고 반영 중이 되며, Argo CD가 반영을 알리면 성공이다`() {
        val id = requestDev()

        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }

        assertEquals("DEPLOYING", status())
        assertEquals(image("a"), appColumn("develop_image_name"))
        assertEquals(1, store.commits.size)

        // 아직 Application이 없거나 반영 전이면 그대로입니다.
        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }
        assertEquals("DEPLOYING", status())

        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }
        assertEquals("DEPLOYING", status(), "주소 Application이 반영되기 전입니다.")
        assertNull(appColumn("develop_healthy_deployment_id"), "반영을 확인하기 전에는 정상 기동한 release로 기록하지 않습니다.")

        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        repeat(2) { argoWebhook("$appJob-routing").andExpect { status { isNoContent() } } }
        assertEquals("SUCCEEDED", status())
        assertEquals(id.value, appColumn("develop_healthy_deployment_id"), "재시작은 이 release로 띄웁니다(S15P31A406-398).")

        // 끝난 배포에 늦게 온 알림은 상태를 바꾸지 않습니다.
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Degraded")
        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }
        assertEquals("SUCCEEDED", status())
    }

    @Test
    fun `반영한 release가 유예가 지나도 Degraded면 실패다`() {
        val id = requestDev()
        // 커밋이 유예(5분)보다 오래전인 것으로 둡니다.
        store.now = OffsetDateTime.now().minusMinutes(6)
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", checkNotNull(store.head), "Degraded")

        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }

        assertEquals("FAILED", status())
        assertNull(appColumn("develop_healthy_deployment_id"))
    }

    @Test
    fun `커밋 직후 release가 잠깐 Degraded여도 실패로 확정하지 않고, 나중에 Healthy가 되면 성공이다`() {
        // pod가 startup·readiness probe를 기다리거나 환경 변수 ExternalSecret이 아직 Secret을 만들지 못한 동안입니다(S15P31A406-372).
        val id = requestDev()
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Degraded")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Degraded")

        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }
        assertEquals("DEPLOYING", status())

        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }
        assertEquals("SUCCEEDED", status())
    }

    @Test
    fun `커밋 직후 주소 Application의 OutOfSync·Degraded 알림으로는 실패로 확정하지 않는다`() {
        // 운영 2026-10-29 프로젝트 17의 두 사례입니다. 첫 알림이 주소 Application에서 왔고, 그때 release Application은 아직 없었습니다.
        val id = requestDev()
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        val head = checkNotNull(store.head)

        listOf(ArgoApplication("OutOfSync", head, "Degraded"), ArgoApplication("Synced", head, "Degraded")).forEach { routing ->
            argoCd.applications["$appJob-routing"] = routing
            argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }
            assertEquals("DEPLOYING", status(), "주소 Application $routing")
        }

        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook(releaseApplication(id)).andExpect { status { isNoContent() } }
        assertEquals("SUCCEEDED", status())
    }

    @Test
    fun `알림이 오지 않아도 유예나 시간 초과가 지난 뒤 다시 확인해 실패로 끝낸다`() {
        val degraded = requestDev()
        store.now = OffsetDateTime.now().minusMinutes(6)
        jenkinsWebhook(degraded, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        argoCd.applications[releaseApplication(degraded)] = ArgoApplication("Synced", checkNotNull(store.head), "Degraded")

        devDeployStatusService.recheckReflection(projectId, degraded)
        assertEquals("FAILED", status())

        val timedOut = requestDev()
        store.now = OffsetDateTime.now().minusMinutes(11)
        jenkinsWebhook(timedOut, "SUCCESS", image("b")).andExpect { status { isNoContent() } }

        devDeployStatusService.recheckReflection(projectId, timedOut)
        assertEquals("FAILED", status())
    }

    @Test
    fun `반영 판정으로 실패한 배포가 나중에 Synced·Healthy가 되면 성공으로 바로잡는다`() {
        val id = requestDev()
        store.now = OffsetDateTime.now().minusMinutes(11)
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        val head = checkNotNull(store.head)
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Degraded")
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }
        assertEquals("FAILED", status(), "시간 초과입니다.")

        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }

        assertEquals("SUCCEEDED", status())
        assertEquals(id.value, appColumn("develop_healthy_deployment_id"))
    }

    @Test
    fun `빌드가 실패한 배포는 Argo CD 알림이 와도 성공으로 바꾸지 않는다`() {
        // 앞선 배포가 반영돼 있어 주소 Application은 Synced·Healthy입니다.
        val previous = requestDev()
        jenkinsWebhook(previous, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(previous)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }
        assertEquals("SUCCEEDED", status())

        val failed = requestDev()
        jenkinsWebhook(failed, "FAILURE").andExpect { status { isNoContent() } }
        argoWebhook("$appJob-routing").andExpect { status { isNoContent() } }

        assertEquals("FAILED", status())
        assertEquals(failed.value, appColumn("develop_deployment_id"))
    }

    @Test
    fun `환경 변수 목록을 읽지 못하면 플랫폼 실패로 끝내고 Jenkins가 다시 보내지 않게 204로 응답한다`() {
        // 운영 2026-10-29 프로젝트 21: Parameter Store 권한이 없어 HOOK-01이 오류로 끝나고, Jenkins가 같은 알림을 계속 다시 보냈습니다(S15P31A406-371).
        appEnv.failOnList = true
        val id = requestDev()

        repeat(2) { jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } } }

        assertEquals("FAILED", status())
        assertNull(appColumn("develop_image_name"), "배포하지 않은 이미지는 기록하지 않습니다.")
        assertEquals(0, store.commits.size)

        // Jenkins 빌드는 성공이지만 DEP-06·DEP-09는 플랫폼 실패로 보여 줍니다.
        jenkins.putRun(appJob, id.value, succeededRun(image("a")))
        mockMvc.get("/api/v1/deployments/${id.value}/pipeline") { auth(ownerId) }.andExpect {
            jsonPath("$.data.status") { value("FAILED") }
            jsonPath("$.data.failedStage") { value("Platform") }
            jsonPath("$.data.platformFailure") { value(true) }
            jsonPath("$.data.stages[?(@.name == 'Deploy Dev')].status") { value("NOT_RUN") }
        }
        mockMvc.get("/api/v1/deployments/${id.value}/failure") { auth(ownerId) }.andExpect {
            jsonPath("$.data.platformFailure") { value(true) }
            jsonPath("$.data.failures[0].title") { value(containsString("배포 플랫폼이 결과를 처리하지 못했습니다")) }
        }

        // 다시 배포하면 새 배포로 진행합니다.
        appEnv.failOnList = false
        val retried = requestDev()
        jenkinsWebhook(retried, "SUCCESS", image("b")).andExpect { status { isNoContent() } }
        assertEquals("DEPLOYING", status())
    }

    @Test
    fun `배포 정의 저장소에 커밋하지 못해도 플랫폼 실패로 끝내고 204로 응답한다`() {
        store.failOnCommit = true
        val id = requestDev()

        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }

        assertEquals("FAILED", status())
        assertNull(appColumn("develop_image_name"))
    }

    @Test
    fun `앞선 배포와 다른 앱의 알림은 최근 배포 상태를 바꾸지 않는다`() {
        val first = requestDev()
        val latest = requestDev()

        jenkinsWebhook(first, "FAILURE").andExpect { status { isNoContent() } }
        assertEquals("BUILDING", status())
        assertEquals(latest.value, appColumn("develop_deployment_id"))

        jenkinsWebhook(latest, "SUCCESS", image("b")).andExpect { status { isNoContent() } }
        assertEquals("DEPLOYING", status())
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(first)] = ArgoApplication("Synced", head, "Degraded")
        listOf(releaseApplication(first), "gscode-platform", "oil-stock-${projectId + 1}-routing", "argocd").forEach {
            argoWebhook(it).andExpect { status { isNoContent() } }
        }
        assertEquals("DEPLOYING", status())
    }

    @Test
    fun `Argo CD 반영 알림을 받지 않는 환경은 빌드가 성공하면 바로 성공이다`() {
        argoCd.enabled = false
        val id = requestDev()

        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }

        assertEquals("SUCCEEDED", status())
    }

    @Test
    fun `Argo CD 웹훅은 자기 토큰으로만 받고, 필수 값이 빠지면 ERR-COMMON-01이다`() {
        argoWebhook("$appJob-routing", token = null).andExpect { error(401, "ERR-HOOK-01") }
        argoWebhook("$appJob-routing", token = "test-webhook-token").andExpect { error(401, "ERR-HOOK-01") }
        mockMvc
            .post("/api/v1/webhooks/argocd") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, ARGOCD_TOKEN)
                contentType = MediaType.APPLICATION_JSON
                content = """{"healthStatus": "Healthy"}"""
            }.andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `빌드 중인 배포를 취소하면 Jenkins 실행을 멈추고 취소로 두며, 늦게 온 성공 알림은 반영하지 않는다`() {
        val id = requestDev()
        jenkins.putRun(appJob, id.value, PipelineRun(PipelineStatus.IN_PROGRESS, buildNumber = 3))

        cancel(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.deploymentId") { value(id.value) }
            jsonPath("$.data.status") { value("CANCELED") }
        }

        assertEquals(listOf(appJob to id.value), jenkins.canceled)
        assertEquals("CANCELED", status())
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }
        assertEquals("CANCELED", status())
        assertNull(appColumn("develop_image_name"))
        assertEquals(0, store.commits.size)
    }

    @Test
    fun `웹훅을 놓친 배포를 취소하면 멈추지 않고 Jenkins 결과로 바로잡는다`() {
        val failed = requestDev()
        jenkins.putRun(appJob, failed.value, PipelineRun(PipelineStatus.FAILED, buildNumber = 3))

        cancel(failed, ownerId).andExpect { jsonPath("$.data.status") { value("FAILED") } }
        assertEquals("FAILED", status())

        val succeeded = requestDev()
        jenkins.putRun(
            appJob,
            succeeded.value,
            PipelineRun(PipelineStatus.SUCCEEDED, buildNumber = 4, report = PipelineReport(imageName = image("c"))),
        )

        cancel(succeeded, ownerId).andExpect { jsonPath("$.data.status") { value("DEPLOYING") } }
        assertEquals("DEPLOYING", status())
        assertEquals(image("c"), appColumn("develop_image_name"))
        assertEquals(1, store.commits.size)
        assertTrue(jenkins.canceled.isEmpty())
    }

    @Test
    fun `반영 중인 배포는 취소할 수 없고, 반영이 끝났으면 결과를 돌려준다`() {
        val id = requestDev()
        jenkinsWebhook(id, "SUCCESS", image("a")).andExpect { status { isNoContent() } }

        cancel(id, ownerId).andExpect { error(409, "ERR-DEP-12") }
        assertEquals("DEPLOYING", status())

        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(id)] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications["$appJob-routing"] = ArgoApplication("Synced", head, "Healthy")
        cancel(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("SUCCEEDED") }
        }
        assertEquals("SUCCEEDED", status())
    }

    @Test
    fun `배포 취소는 담당 현업자와 관리자만 하고, 없는 배포는 ERR-DEP-01이다`() {
        val id = requestDev()
        jenkins.putRun(appJob, id.value, PipelineRun(PipelineStatus.QUEUED))

        cancel(id, otherId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals("BUILDING", status())
        cancel(id, adminId).andExpect { jsonPath("$.data.status") { value("CANCELED") } }

        cancel(DeploymentId.create(projectId), ownerId).andExpect { error(404, "ERR-DEP-01") }
        mockMvc.post("/api/v1/deployments/not-an-id/cancel") { auth(ownerId) }.andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `빌드 로그는 담당 현업자와 관리자가 뒷부분을 비밀값을 가려 본다`() {
        val id = requestDev()
        jenkins.putLog(
            appJob,
            id.value,
            BuildLog(7, "npm ERR! 401 glpat-abcdefghijklmnopqrstu\nDB_PASSWORD=hunter22\nnpm ERR! build failed\n", truncated = true),
        )

        logs(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.deploymentId") { value(id.value) }
            jsonPath("$.data.buildNumber") { value(7) }
            jsonPath("$.data.truncated") { value(true) }
            jsonPath("$.data.log") { value(containsString("npm ERR! build failed")) }
            jsonPath("$.data.log") { value(containsString("DB_PASSWORD=****")) }
            jsonPath("$.data.log") { value(not(containsString("glpat-"))) }
            jsonPath("$.data.log") { value(not(containsString("hunter22"))) }
        }
        assertEquals(512 * 1024, jenkins.lastLogMaxBytes)
        logs(id, adminId).andExpect { status { isOk() } }
        logs(id, otherId).andExpect { error(403, "ERR-COMMON-03") }
        logs(DeploymentId.create(projectId), ownerId).andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `보안 검사 결과는 담당 현업자와 관리자가 빌드 로그의 마지막 결과 줄로 본다`() {
        val id = requestDev()
        // 빌드 중에는 사용자 코드가 결과 줄을 흉내 낼 수 있으므로 로그를 읽지 않고 검사 중으로 둡니다.
        jenkins.putRun(appJob, id.value, PipelineRun(PipelineStatus.IN_PROGRESS, buildNumber = 7))
        jenkins.putLog(appJob, id.value, BuildLog(7, "${TRIVY_MARKER}{\"status\":\"PASS\"}\n", truncated = false))
        securityScan(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.state") { value("RUNNING") }
            jsonPath("$.data.result") { value(null) }
        }

        jenkins.putRun(appJob, id.value, finishedRun(PipelineStatus.FAILED, StageStatus.FAILURE))
        jenkins.putLog(
            appJob,
            id.value,
            BuildLog(
                7,
                "npm test\n${TRIVY_MARKER}{\"status\":\"PASS\"}\n[gscode] 취약점: HIGH 1건\n${TRIVY_MARKER}$FAIL_RESULT\n" +
                    "[gscode] 보안 검사에서 고칠 버전이 있는 CRITICAL·HIGH 취약점 1건을 찾았습니다.\n",
                truncated = true,
            ),
        )
        securityScan(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.deploymentId") { value(id.value) }
            jsonPath("$.data.buildNumber") { value(7) }
            jsonPath("$.data.state") { value("DONE") }
            jsonPath("$.data.result.status") { value("FAIL") }
            jsonPath("$.data.result.summary.HIGH") { value(1) }
            jsonPath("$.data.result.findings[0].id") { value("CVE-2026-0001") }
            jsonPath("$.data.result.findings[0].package") { value("example-lib") }
            jsonPath("$.data.result.findings[0].fixedVersion") { value("1.2.5") }
            jsonPath("$.data.result.findings[0].blocking") { value(true) }
            jsonPath("$.data.result.trivyVersion") { value("0.76.1") }
            // Jenkins 빌드 주소는 현업자에게 보여 주지 않습니다.
            jsonPath("$.data.result.buildUrl") { value(null) }
        }
        assertEquals(512 * 1024, jenkins.lastLogMaxBytes)
        securityScan(id, adminId).andExpect { status { isOk() } }
        securityScan(id, otherId).andExpect { error(403, "ERR-COMMON-03") }
        securityScan(DeploymentId.create(projectId), ownerId).andExpect { error(404, "ERR-DEP-01") }
        mockMvc.get("/api/v1/deployments/not-an-id/security-scan") { auth(ownerId) }.andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `AI 도구용 보안 검사 목록과 세부는 같은 결과를 한 줄 요약과 취약점 하나로 나눠 준다`() {
        val id = requestDev()
        jenkins.putRun(appJob, id.value, PipelineRun(PipelineStatus.IN_PROGRESS, buildNumber = 7))
        findings(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.state") { value("RUNNING") }
            jsonPath("$.data.result") { value(null) }
        }
        finding(id, "CVE-2026-0001", ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.state") { value("RUNNING") }
            jsonPath("$.data.finding") { value(null) }
        }

        jenkins.putRun(appJob, id.value, finishedRun(PipelineStatus.FAILED, StageStatus.FAILURE))
        jenkins.putLog(appJob, id.value, BuildLog(7, "${TRIVY_MARKER}$FAIL_RESULT\n", truncated = false))
        findings(id, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.deploymentId") { value(id.value) }
            jsonPath("$.data.buildNumber") { value(7) }
            jsonPath("$.data.state") { value("DONE") }
            jsonPath("$.data.result.status") { value("FAIL") }
            jsonPath("$.data.result.summary.HIGH") { value(1) }
            jsonPath("$.data.result.findingCount") { value(1) }
            jsonPath("$.data.result.blockingCount") { value(1) }
            jsonPath("$.data.result.page") { value(1) }
            jsonPath("$.data.result.size") { value(20) }
            jsonPath("$.data.result.hasNext") { value(false) }
            jsonPath("$.data.result.items[0].id") { value("CVE-2026-0001") }
            jsonPath("$.data.result.items[0].package") { value("example-lib") }
            jsonPath("$.data.result.items[0].blocking") { value(true) }
            jsonPath("$.data.result.items[0].fixedVersion") { value("1.2.5") }
            // 목록에는 제목·위치를 넣지 않고, 결과 전체 목록(findings)·빌드 주소도 넣지 않습니다.
            jsonPath("$.data.result.items[0].title") { doesNotExist() }
            jsonPath("$.data.result.findings") { doesNotExist() }
            jsonPath("$.data.result.buildUrl") { doesNotExist() }
        }
        finding(id, "CVE-2026-0001", ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.state") { value("DONE") }
            jsonPath("$.data.finding.vulnerabilityId") { value("CVE-2026-0001") }
            jsonPath("$.data.finding.title") { value("title of CVE-2026-0001") }
            jsonPath("$.data.finding.description") { value("description of CVE-2026-0001") }
            jsonPath("$.data.finding.items[0].target") { value("frontend/package-lock.json") }
            jsonPath("$.data.finding.items[0].package") { value("example-lib") }
            jsonPath("$.data.finding.items[0].installedVersion") { value("1.2.0") }
            jsonPath("$.data.finding.items[0].fixedVersion") { value("1.2.5") }
        }
        finding(id, "CVE-2026-9999", ownerId).andExpect { error(404, "ERR-DEP-20") }
        finding(id, "-CVE-2026-0001", ownerId).andExpect { status { isBadRequest() } }
        mockMvc.get("/api/v1/deployments/${id.value}/security-scan/findings?size=21") { auth(ownerId) }.andExpect {
            error(400, "ERR-COMMON-01")
        }
        mockMvc.get("/api/v1/deployments/${id.value}/security-scan/findings?page=0") { auth(ownerId) }.andExpect {
            error(400, "ERR-COMMON-01")
        }
        findings(id, adminId).andExpect { status { isOk() } }
        findings(id, otherId).andExpect { error(403, "ERR-COMMON-03") }
        finding(id, "CVE-2026-0001", otherId).andExpect { error(403, "ERR-COMMON-03") }
        findings(DeploymentId.create(projectId), ownerId).andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `보안 검사 단계를 실행하지 않은 빌드는 NOT_RUN, 결과 줄을 찾지 못하면 UNAVAILABLE이다`() {
        val id = requestDev()
        jenkins.putLog(appJob, id.value, BuildLog(7, "${TRIVY_MARKER}{\"status\":\"PASS\"}\n", truncated = false))
        // 테스트 단계에서 실패해 보안 검사를 하지 않았으면, 사용자 코드가 찍은 결과 줄이 있어도 믿지 않습니다.
        jenkins.putRun(appJob, id.value, finishedRun(PipelineStatus.FAILED, StageStatus.NOT_RUN))
        securityScan(id, ownerId).andExpect { jsonPath("$.data.state") { value("NOT_RUN") } }
        // 보안 검사 단계가 생기기 전의 빌드입니다.
        jenkins.putRun(appJob, id.value, succeededRun(image("a")))
        securityScan(id, ownerId).andExpect { jsonPath("$.data.state") { value("NOT_RUN") } }

        jenkins.putRun(appJob, id.value, finishedRun(PipelineStatus.SUCCEEDED, StageStatus.SUCCESS))
        jenkins.putLog(appJob, id.value, BuildLog(7, "[gscode] 보안 검사를 통과했습니다.\n", truncated = false))
        securityScan(id, ownerId).andExpect {
            jsonPath("$.data.state") { value("UNAVAILABLE") }
            jsonPath("$.data.result") { value(null) }
        }
        // 로그 앞부분이 잘려 결과 줄 가운데부터 읽었거나 깨진 줄이면 찾지 못한 것으로 봅니다.
        jenkins.putLog(appJob, id.value, BuildLog(7, "${TRIVY_MARKER}{\"status\":\n", truncated = true))
        securityScan(id, ownerId).andExpect { jsonPath("$.data.state") { value("UNAVAILABLE") } }
    }

    private fun requestDev(): DeploymentId {
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/dev") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"gitRef": "main"}"""
            }.andExpect { status { isAccepted() } }
        return checkNotNull(DeploymentId.parse(checkNotNull(appColumn("develop_deployment_id"))))
    }

    private fun succeededRun(imageName: String) =
        PipelineRun(
            status = PipelineStatus.SUCCEEDED,
            buildNumber = 1,
            report =
                PipelineReport(
                    imageName = imageName,
                    stages = listOf("Verify", "Build", "Test", "Push Image").map { StageReport(it, StageStatus.SUCCESS, 1000) },
                ),
        )

    private fun jenkinsWebhook(
        id: DeploymentId,
        result: String,
        imageName: String? = null,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {"requestId": "${id.value}", "projectId": $projectId, "result": "$result", "buildNumber": 1,
                 "imageName": ${imageName?.let { "\"$it\"" }}}
                """.trimIndent()
        }

    /** Argo CD Notifications 템플릿(argocd-values.yaml)이 보내는 본문과 같은 모양입니다. 플랫폼은 이름만 믿습니다. */
    private fun argoWebhook(
        application: String,
        token: String? = ARGOCD_TOKEN,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/argocd") {
            token?.let { header(WebhookTokenInterceptor.TOKEN_HEADER, it) }
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {"application": "$application", "project": "gscode-apps", "revision": "commit-1",
                 "syncStatus": "Synced", "healthStatus": "Healthy", "operationPhase": "Succeeded"}
                """.trimIndent()
        }

    private fun securityScan(
        id: DeploymentId,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/deployments/${id.value}/security-scan") { auth(memberId) }

    private fun findings(
        id: DeploymentId,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/deployments/${id.value}/security-scan/findings") { auth(memberId) }

    private fun finding(
        id: DeploymentId,
        vulnerabilityId: String,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/deployments/${id.value}/security-scan/findings/$vulnerabilityId") { auth(memberId) }

    /** 보안 검사 단계까지 결과가 있는 끝난 빌드입니다. [securityScan]이 보안 검사 단계의 결과입니다. */
    private fun finishedRun(
        status: PipelineStatus,
        securityScan: StageStatus,
    ) = PipelineRun(
        status = status,
        buildNumber = 7,
        report =
            PipelineReport(
                stages =
                    listOf("Verify", "Build", "Lint", "Test", "Push Image").map { StageReport(it, StageStatus.SUCCESS, 1000) } +
                        StageReport("Security Scan", securityScan, if (securityScan == StageStatus.NOT_RUN) null else 1000),
            ),
    )

    private fun cancel(
        id: DeploymentId,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.post("/api/v1/deployments/${id.value}/cancel") { auth(memberId) }

    private fun logs(
        id: DeploymentId,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/deployments/${id.value}/logs") { auth(memberId) }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth(memberId: Long) {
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

    private fun image(digestFill: String) = "registry.example.com/apps/oil-stock-$projectId@sha256:${digestFill.repeat(64)}"

    private fun status(): String? = appColumn("develop_deploy_status::text")

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val TRIVY_MARKER = "[gscode-trivy-result] "

        /** infra/jenkins/ci/trivy.sh의 trivy_result가 남기는 모양입니다. */
        val FAIL_RESULT =
            """
            {"status":"FAIL","scannedAt":"2026-11-05T10:00:00+09:00","trivyVersion":"0.76.1","dbUpdatedAt":"2026-11-05T00:00:00Z",
            "summary":{"CRITICAL":0,"HIGH":1,"MEDIUM":0,"LOW":0,"UNKNOWN":0},
            "findings":[{"id":"CVE-2026-0001","severity":"HIGH","target":"frontend/package-lock.json","package":"example-lib",
            "installedVersion":"1.2.0","fixedVersion":"1.2.5","title":"title of CVE-2026-0001",
            "description":"description of CVE-2026-0001","blocking":true}],
            "buildUrl":"https://jenkins.example.com/job/apps/job/oil-stock/7/","error":null}
            """.trimIndent().replace("\n", "")

        const val ARGOCD_TOKEN = "test-argocd-webhook-token"
    }
}
