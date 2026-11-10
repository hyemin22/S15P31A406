package kr.co.gscode.deployment.manifest

import kr.co.gscode.deployment.appenv.AppEnvRelease
import kr.co.gscode.deployment.appenv.FakeAppEnvStore
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.argocd.JobContainerState
import kr.co.gscode.deployment.argocd.PodProblem
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.domain.TemplateStatus
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 배포 정의 커밋 규칙(개발 배포, 승격)과 개발 배포 단계 판정(DEP-06) 단위 테스트입니다. */
class DeployManifestServiceTest {
    private val store = FakeDeployManifestStore().apply { enabled = true }
    private val argoCd = FakeArgoCdClient().apply { enabled = true }
    private var now: OffsetDateTime = store.now
    private val clock =
        object : Clock() {
            override fun getZone() = ZoneOffset.ofHours(9)

            override fun withZone(zone: java.time.ZoneId?) = this

            override fun instant() = now.toInstant()
        }
    private val service = DeployManifestService(store, argoCd, clock)

    private val container = app(3, "oil-stock", AppType.FE_BE)
    private val static = app(4, "sales", AppType.STATIC_WEBSITE)

    @BeforeEach
    fun setUp() {
        store.files.clear()
        store.commits.clear()
    }

    @Test
    fun `중단 설정 이전 커밋의 Healthy는 DB 삭제를 허용하지 않는다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        val runningCommit = checkNotNull(store.head)
        service.setRunning(container, RouteEnv.DEV, running = false)
        val application = releaseApplication(container, id)
        argoCd.applications[application] = ArgoApplication("Synced", runningCommit, "Healthy")
        assertFalse(service.isStopped(container))

        argoCd.applications[application] = ArgoApplication("Synced", store.head, "Healthy", "Running")
        assertFalse(service.isStopped(container))
        argoCd.applications[application] = ArgoApplication("Synced", store.head, "Healthy", "Succeeded")
        assertTrue(service.isStopped(container))

        service.setRunning(container, RouteEnv.DEV, running = true)
        assertFalse(service.isStopped(container))
    }

    @Test
    fun `컨테이너 앱의 첫 개발 배포는 앱 정의, release, 개발 주소를 커밋 하나로 만든다`() {
        val id = deploymentId(3, 'a')

        service.deployDev(container, id, image("a"))

        assertEquals(1, store.commits.size)
        assertEquals("deploy: oil-stock-3 개발 배포 ${id.value}", store.commits.single().message)
        assertEquals("name: oil-stock-3\ndomain: oil-stock\ntype: FE_BE\nnamespace: app-3\n", store.files["apps/oil-stock-3/app.yaml"])
        assertEquals(
            "release: ${id.value}\nnamespace: app-3\nimage: ${image("a")}\n",
            store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"],
        )
        assertEquals("dev:\n  release: ${id.value}\n", store.files["apps/oil-stock-3/routing.yaml"])
        assertEquals(listOf("oil-stock-3-routing"), argoCd.refreshed)
    }

    @Test
    fun `앱을 삭제하면 그 앱 디렉터리만 커밋 하나로 지우고 다시 불러도 커밋하지 않는다`() {
        service.deployDev(container, deploymentId(3, 'a'), image("a"))
        service.deployDev(static, deploymentId(4, 'b'), image("b", "sales-4"))
        argoCd.refreshed.clear()

        service.removeApp(container)

        assertEquals("deploy: oil-stock-3 앱 삭제", store.commits.last().message)
        assertTrue(store.files.keys.none { it.startsWith("apps/oil-stock-3/") })
        assertTrue(store.files.keys.any { it.startsWith("apps/sales-4/") })
        assertEquals(listOf("oil-stock-3-routing"), argoCd.refreshed)

        val commits = store.commits.size
        service.removeApp(container)
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `정적 앱은 산출물을 artifact로 적고 개발 주소에 S3 경로를 함께 적는다`() {
        val id = deploymentId(4, 'b')

        service.deployDev(static, id, image("b", "sales-4"))

        assertEquals(
            "release: ${id.value}\nnamespace: app-4\nartifact: ${image("b", "sales-4")}\n",
            store.files["apps/sales-4/releases/${id.value}/values.yaml"],
        )
        assertEquals(
            "dev:\n  release: ${id.value}\n  staticRoot: /sales-4/sha256-${"b".repeat(64)}\n",
            store.files["apps/sales-4/routing.yaml"],
        )
    }

    @Test
    fun `같은 웹훅이 다시 오면 커밋하지 않는다`() {
        val id = deploymentId(3, 'a')

        repeat(2) { service.deployDev(container, id, image("a")) }

        assertEquals(1, store.commits.size)
    }

    @Test
    fun `다시 개발 배포하면 운영 release는 두고, 어느 주소도 가리키지 않는 이전 개발 release는 지운다`() {
        val first = deploymentId(3, 'a')
        val second = deploymentId(3, 'b')
        val third = deploymentId(3, 'c')
        service.deployDev(container, first, image("a"))
        service.promote(container, image("a"))

        service.deployDev(container, second, image("b"))
        assertEquals(setOf(first.value, second.value), releaseIds(container))

        service.deployDev(container, third, image("c"))
        assertEquals(setOf(first.value, third.value), releaseIds(container))
        assertEquals("dev:\n  release: ${third.value}\nprod:\n  release: ${first.value}\n", store.files["apps/oil-stock-3/routing.yaml"])
    }

    @Test
    fun `실행을 멈추면 주소가 가리키는 release에 replicas 0을 적고, 다시 켜면 지운다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        service.promote(container, image("a"))
        val path = "apps/oil-stock-3/releases/${id.value}/values.yaml"

        service.setRunning(container, RouteEnv.PROD, running = false)
        assertEquals("release: ${id.value}\nnamespace: app-3\nimage: ${image("a")}\nreplicas: 0\n", store.files[path])
        assertEquals("deploy: oil-stock-3 prod 실행 정지 ${id.value}", store.commits.last().message)

        // 이미 멈췄으면 커밋하지 않고, 승격 직후라 같은 release를 가리키는 개발 주소도 이미 멈춘 상태입니다.
        val commits = store.commits.size
        service.setRunning(container, RouteEnv.PROD, running = false)
        service.setRunning(container, RouteEnv.DEV, running = false)
        assertEquals(commits, store.commits.size)

        service.setRunning(container, RouteEnv.PROD, running = true)
        assertEquals("release: ${id.value}\nnamespace: app-3\nimage: ${image("a")}\n", store.files[path])
        assertEquals("deploy: oil-stock-3 prod 실행 재개 ${id.value}", store.commits.last().message)
    }

    @Test
    fun `컨테이너 앱의 새 release에는 지금의 환경 변수 이름과 버전을 적고 값은 적지 않는다`() {
        val appEnv = FakeAppEnvStore().apply { put(3, "WEATHER_API_KEY", "k-secret-123", secret = true) }
        val withEnv = DeployManifestService(store, argoCd, clock, appEnv)
        val id = deploymentId(3, 'a')

        withEnv.deployDev(container, id, image("a"))

        val version = AppEnvRelease.of(appEnv.list(3))!!.version
        assertEquals(
            "release: ${id.value}\nnamespace: app-3\nimage: ${image("a")}\nenvKeys: WEATHER_API_KEY\nenvVersion: $version\n",
            store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"],
        )
        assertTrue(store.files.values.none { it.contains("k-secret-123") })

        // 정적 앱은 pod가 없어 적지 않습니다.
        appEnv.put(4, "API_BASE_URL", "x", secret = false)
        withEnv.deployDev(static, deploymentId(4, 'a'), image("a", "sales-4"))
        assertTrue(
            store.files
                .filterKeys { it.startsWith("apps/sales-4/releases/") }
                .values
                .none { it.contains("env") },
        )
    }

    @Test
    fun `환경 변수를 바꾸면 개발·공개 주소의 release에 새 버전을 커밋 하나로 적고, 모두 지우면 항목을 지운다`() {
        val dev = deploymentId(3, 'a')
        val next = deploymentId(3, 'b')
        service.deployDev(container, dev, image("a"))
        service.promote(container, image("a"))
        service.deployDev(container, next, image("b"))
        val commits = store.commits.size

        val env = AppEnvRelease(listOf("API_BASE_URL", "WEATHER_API_KEY"), "v0123456789ab")
        assertEquals(setOf(RouteEnv.DEV, RouteEnv.PROD), service.applyEnv(container, env))

        assertEquals(commits + 1, store.commits.size)
        assertEquals("deploy: oil-stock-3 환경 변수 반영 v0123456789ab", store.commits.last().message)
        listOf(dev to "a", next to "b").forEach { (id, digest) ->
            assertEquals(
                "release: ${id.value}\nnamespace: app-3\nimage: ${image(
                    digest,
                )}\nenvKeys: API_BASE_URL,WEATHER_API_KEY\nenvVersion: v0123456789ab\n",
                store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"],
            )
        }
        assertEquals(setOf(RouteEnv.DEV, RouteEnv.PROD), service.runningEnvs(container))

        // 같은 버전이면 커밋하지 않습니다.
        service.applyEnv(container, env)
        assertEquals(commits + 1, store.commits.size)

        service.applyEnv(container, null)
        assertEquals(
            "release: ${dev.value}\nnamespace: app-3\nimage: ${image("a")}\n",
            store.files["apps/oil-stock-3/releases/${dev.value}/values.yaml"],
        )
    }

    @Test
    fun `정적 앱이나 배포한 적 없는 앱은 환경 변수를 적을 release가 없다`() {
        service.deployDev(static, deploymentId(4, 'a'), image("a", "sales-4"))
        val commits = store.commits.size
        val env = AppEnvRelease(listOf("A"), "v0123456789ab")

        assertEquals(emptySet(), service.applyEnv(static, env))
        assertEquals(emptySet(), service.applyEnv(container, env))
        assertEquals(emptySet(), service.runningEnvs(container))
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `release를 멈추거나 승격해도 환경 변수 항목은 그대로다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        service.applyEnv(container, AppEnvRelease(listOf("A"), "v0123456789ab"))

        service.promote(container, image("a"))
        service.setRunning(container, RouteEnv.PROD, running = false)

        assertEquals(
            "release: ${id.value}\nnamespace: app-3\nimage: ${image("a")}\nreplicas: 0\nenvKeys: A\nenvVersion: v0123456789ab\n",
            store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"],
        )
    }

    @Test
    fun `정적 앱이나 주소가 없는 환경은 실행을 바꿀 것이 없어 커밋하지 않는다`() {
        service.deployDev(static, deploymentId(4, 'a'), image("a", "sales-4"))
        service.deployDev(container, deploymentId(3, 'a'), image("a"))
        val commits = store.commits.size

        service.setRunning(static, RouteEnv.DEV, running = false)
        service.setRunning(container, RouteEnv.PROD, running = false)

        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `승격하면 공개 주소가 개발 주소의 release를 가리키고 이전 운영 release를 지운다`() {
        val first = deploymentId(4, 'a')
        val second = deploymentId(4, 'b')
        service.deployDev(static, first, image("a", "sales-4"))
        service.promote(static, image("a", "sales-4"))
        service.deployDev(static, second, image("b", "sales-4"))

        service.promote(static, image("b", "sales-4"))

        assertEquals("deploy: sales-4 승격 ${second.value}", store.commits.last().message)
        val root = "/sales-4/sha256-${"b".repeat(64)}"
        assertEquals(
            "dev:\n  release: ${second.value}\n  staticRoot: $root\nprod:\n  release: ${second.value}\n  staticRoot: $root\n",
            store.files["apps/sales-4/routing.yaml"],
        )
        assertEquals(setOf(second.value), releaseIds(static))
    }

    @Test
    fun `개발용 샘플을 받는 확인용 배포는 release에 샘플 값을 적고 app yaml을 켜며, 승격하면 같은 커밋에서 샘플 값을 지운다`() {
        val id = deploymentId(3, 'a')
        val sharedData = ReleaseSharedData("gscode_data_sample", SAMPLE_ENV)
        val dataLake =
            ReleaseDataLake(
                "us-east-2",
                "gscode-app-3",
                "gscode_data_sample",
                "s3://gscode-athena-results-1/app-3/",
                SAMPLE_ENV,
                "gscode-sample-data-1",
            )

        service.deployDev(container, id, image("a"), sharedData = sharedData, dataLake = dataLake)

        val releaseFile = "apps/oil-stock-3/releases/${id.value}/values.yaml"
        val written = checkNotNull(ReleaseManifest.parse(store.files[releaseFile]))
        assertEquals(sharedData, written.sharedData)
        assertEquals(dataLake, written.dataLake)
        assertEquals(
            "name: oil-stock-3\ndomain: oil-stock\ntype: FE_BE\nnamespace: app-3\nsharedData: true\ndataLake: true\n",
            store.files["apps/oil-stock-3/app.yaml"],
        )

        val commits = store.commits.size
        service.promote(container, image("a"))

        assertEquals(commits + 1, store.commits.size)
        assertEquals("deploy: oil-stock-3 승격 ${id.value}", store.commits.last().message)
        val promoted = checkNotNull(ReleaseManifest.parse(store.files[releaseFile]))
        assertNull(promoted.sharedData)
        assertNull(promoted.dataLake)
        assertEquals(image("a"), promoted.image)
        // ServiceAccount를 만드는 app.yaml 값은 한 번 켜면 그대로 둡니다.
        assertTrue(store.files["apps/oil-stock-3/app.yaml"]!!.contains("sharedData: true"))
    }

    @Test
    fun `개발 주소의 release가 심사한 산출물이 아니면 ERR-DEP-09이고 커밋하지 않는다`() {
        service.deployDev(container, deploymentId(3, 'a'), image("a"))

        val error = assertFailsWith<BusinessException> { service.promote(container, image("b")) }

        assertEquals(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED, error.errorCode)
        assertEquals(1, store.commits.size)
    }

    @Test
    fun `개발 배포한 적이 없으면 승격할 수 없다`() {
        val error = assertFailsWith<BusinessException> { service.promote(container, image("a")) }

        assertEquals(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED, error.errorCode)
    }

    @Test
    fun `digest가 없는 산출물이나 저장소 설정이 없으면 아무것도 하지 않는다`() {
        service.deployDev(container, deploymentId(3, 'a'), "dummy/oil-stock-3:12")
        service.promote(container, "dummy/oil-stock-3:12")
        store.enabled = false
        service.deployDev(container, deploymentId(3, 'a'), image("a"))
        service.promote(container, image("a"))

        assertTrue(store.commits.isEmpty())
        assertNull(service.devDeployStage(container, deploymentId(3, 'a')))
    }

    @Test
    fun `커밋하지 않은 배포는 NOT_DEPLOYED, 다음 배포로 바뀐 배포는 SUCCEEDED다`() {
        val first = deploymentId(3, 'a')
        assertEquals(DevDeployStage.NOT_DEPLOYED, service.devDeployStage(container, first))

        service.deployDev(container, first, image("a"))
        service.deployDev(container, deploymentId(3, 'b'), image("b"))

        assertEquals(DevDeployStage.SUCCEEDED, service.devDeployStage(container, first))
    }

    @Test
    fun `Application이 없거나 이전 커밋 기준으로만 Synced이면 진행 중이다`() {
        val first = deploymentId(3, 'a')
        val second = deploymentId(3, 'b')
        service.deployDev(container, first, image("a"))
        val firstCommit = checkNotNull(store.head)
        service.deployDev(container, second, image("b"))
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, second))

        argoCd.applications["oil-stock-3-routing"] = ArgoApplication("Synced", firstCommit, "Healthy")
        argoCd.applications[releaseApplication(container, second)] = ArgoApplication("Synced", firstCommit, "Healthy")

        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, second))
    }

    @Test
    fun `release와 주소 Application이 그 커밋 이후로 Synced·Healthy이면 성공이다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        val head = checkNotNull(store.head)
        argoCd.applications["oil-stock-3-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications[releaseApplication(container, id)] = ArgoApplication("Synced", head, "Progressing")
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id))

        argoCd.applications[releaseApplication(container, id)] = ArgoApplication("Synced", head, "Healthy")

        assertEquals(DevDeployStage.SUCCEEDED, service.devDeployStage(container, id))
    }

    @Test
    fun `그 커밋 이후에 유예 5분이 지나도 release가 Degraded이거나 10분 안에 반영되지 않으면 실패다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        val head = checkNotNull(store.head)
        argoCd.applications[releaseApplication(container, id)] = ArgoApplication("Synced", head, "Degraded")
        // 새 pod가 probe를 기다리거나 환경 변수 ExternalSecret이 준비 중인 동안의 Degraded입니다(S15P31A406-372).
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id))
        now = store.now.plusMinutes(5)
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id))
        now = store.now.plusMinutes(5).plusSeconds(1)
        assertEquals(DevDeployStage.FAILED, service.devDeployStage(container, id))

        argoCd.applications.clear()
        now = store.now.plusMinutes(10)
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id))
        now = store.now.plusMinutes(10).plusSeconds(1)
        assertEquals(DevDeployStage.FAILED, service.devDeployStage(container, id))
    }

    @Test
    fun `release의 Service가 생기기 전에 주소 Application이 잠깐 Degraded인 것은 실패로 보지 않는다`() {
        // 로컬 확인 때 본 순서입니다. 주소 Application이 먼저 반영돼 HTTPRoute가 아직 없는 Service를 가리키면 Argo CD는 Degraded라고 합니다.
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        val head = checkNotNull(store.head)
        argoCd.applications["oil-stock-3-routing"] = ArgoApplication("Synced", head, "Degraded")
        argoCd.applications[releaseApplication(container, id)] = ArgoApplication("Synced", head, "Progressing")

        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id))

        now = store.now.plusMinutes(10).plusSeconds(1)
        assertEquals(DevDeployStage.FAILED, service.devDeployStage(container, id))
    }

    @Test
    fun `커밋 직후 release Application이 없고 주소 Application이 OutOfSync·Degraded여도 실패로 보지 않는다`() {
        // 운영 2026-10-29 프로젝트 17의 첫 알림 때 상태입니다. ApplicationSet은 release Application을 몇십 초 뒤에 만듭니다.
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        val head = checkNotNull(store.head)
        now = store.now.plusSeconds(7)

        listOf(ArgoApplication("OutOfSync", head, "Degraded"), ArgoApplication("Synced", head, "Degraded")).forEach { routing ->
            argoCd.applications["oil-stock-3-routing"] = routing
            assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id), "주소 Application $routing")
        }
    }

    @Test
    fun `release Application 이름은 ApplicationSet과 같은 규칙이다`() {
        // ApplicationSet(gscode-releases)의 `<앱>-r{{ .release | sha256sum | trunc 10 }}`. 로컬 확인 때 만든 이름과 같습니다.
        val id = DeploymentId.parse("902-97a0d586c96d12260c32f5a8484d5635")!!

        assertEquals("sample-api-902-r5810b25a18", releaseApplication(app(902, "sample-api", AppType.FE_BE), id))
    }

    private fun releaseIds(app: App): Set<String> =
        store.files.keys
            .filter { it.startsWith("apps/${AppDirectory(app).name}/releases/") }
            .map { it.substringAfter("/releases/").substringBefore('/') }
            .toSet()

    private fun releaseApplication(
        app: App,
        id: DeploymentId,
    ) = AppDirectory(app).releaseApplication(id.value)

    @Test
    fun `공용 데이터와 Athena 설정은 지정한 release에 한 커밋으로 적고, 그 release Application을 바로 다시 읽게 한다`() {
        val id = deploymentId(3, 'a')
        val sharedData = ReleaseSharedData("gscode_data")
        val dataLake = ReleaseDataLake("us-east-2", "gscode-app-3", "gscode_data", "s3://gscode-athena-results-1/app-3/")
        service.deployDev(container, id, image("a"))
        assertNull(service.setReleaseData(container, "dep-none", sharedData, dataLake), "release가 없으면 적지 않습니다.")
        assertNull(service.prodRelease(container), "아직 공개 주소가 없습니다.")
        argoCd.refreshed.clear()
        val commits = store.commits.size

        // 공개 승인은 공개 주소를 바꾸기 전에 심사한(개발 주소의) release에 적습니다.
        assertNotNull(service.setReleaseData(container, id.value, sharedData, dataLake))
        assertEquals(commits + 1, store.commits.size, "두 값을 한 커밋으로 적습니다.")
        val path = "apps/oil-stock-3/releases/${id.value}/values.yaml"
        val values = assertNotNull(ReleaseManifest.parse(store.files[path]))
        assertEquals(sharedData, values.sharedData)
        assertEquals(dataLake, values.dataLake)
        assertEquals(values, service.releaseManifest(container, id.value))
        assertEquals(true, AppManifest.isSharedDataOn(store.files["apps/oil-stock-3/app.yaml"]))
        assertTrue(store.files["apps/oil-stock-3/app.yaml"].orEmpty().contains("dataLake: true"))
        assertEquals(
            listOf("oil-stock-3-routing", releaseApplication(container, id)),
            argoCd.refreshed,
            "값이 바뀐 release Application은 Argo CD 주기를 기다리지 않고 다시 읽게 합니다.",
        )
        assertNull(service.setReleaseData(container, id.value, sharedData, dataLake), "이미 같으면 커밋하지 않습니다.")

        // 반영하지 못해 되돌리면 값만 지우고 ServiceAccount 표시는 남깁니다.
        assertNotNull(service.setReleaseData(container, id.value, null, null))
        assertNull(ReleaseManifest.parse(store.files[path])?.sharedData)
        assertNull(ReleaseManifest.parse(store.files[path])?.dataLake)
        assertEquals(true, AppManifest.isSharedDataOn(store.files["apps/oil-stock-3/app.yaml"]), "ServiceAccount는 남깁니다.")
        assertTrue(store.files["apps/oil-stock-3/app.yaml"].orEmpty().contains("dataLake: true"))

        service.promote(container, image("a"))
        assertEquals(id.value, service.prodRelease(container))
    }

    @Test
    fun `테스트 DB로 되돌리면 release의 공용 데이터도 지운다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        service.setReleaseData(container, id.value, ReleaseSharedData("gscode_data"), null)

        // 앱 DB 전환 실패 처리처럼 release를 테스트 DB로 되돌리면 공용 데이터도 빠집니다.
        service.setReleaseDatabase(container, id.value, ReleaseDatabase("app_3_1", "dev"))
        assertNull(ReleaseManifest.parse(store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"])?.sharedData)
        assertEquals(true, AppManifest.isSharedDataOn(store.files["apps/oil-stock-3/app.yaml"]), "ServiceAccount는 남깁니다.")
    }

    @Test
    fun `공개 승인 전환은 심사한 release의 DB만 바꿔 커밋하고, 그 커밋 뒤의 마이그레이션과 기동을 따로 본다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"), ReleaseDatabase("app_3_1", "dev"))
        assertEquals(id.value, service.reviewedRelease(container, image("a")))
        assertFailsWith<BusinessException> { service.reviewedRelease(container, image("b")) }

        val commit = assertNotNull(service.setReleaseDatabase(container, id.value, ReleaseDatabase("app_3_2", "prod")))
        assertEquals("app_3_2", ReleaseManifest.parse(store.files["apps/oil-stock-3/releases/${id.value}/values.yaml"])?.database?.name)
        assertNull(service.setReleaseDatabase(container, id.value, ReleaseDatabase("app_3_2", "prod")), "이미 같으면 커밋하지 않습니다.")

        val application = AppDirectory(container).releaseApplication(id.value)
        val jobKey = "$application/${DeployManifestService.migrationJobName(application)}/migrate"
        // 커밋 전에 끝난 확인용 배포의 Job은 이번 마이그레이션으로 보지 않습니다.
        argoCd.jobContainers[jobKey] =
            JobContainerState("app-3", "old", commit.committedAt.minusMinutes(5), commit.committedAt.minusMinutes(4), 0)
        argoCd.applications[application] = ArgoApplication("Synced", commit.sha, "Healthy", "Running", commit.sha)
        assertEquals(PromotionRollout(migrated = false, healthy = false), service.promotionRollout(container, id.value, commit))

        val job = JobContainerState("app-3", "new", commit.committedAt.plusSeconds(1), commit.committedAt.plusSeconds(5), 0)
        argoCd.jobContainers[jobKey] = job
        argoCd.applications[application] = ArgoApplication("Synced", commit.sha, "Progressing", "Running", commit.sha)
        assertEquals(PromotionRollout(migrated = true, healthy = false, job = job), service.promotionRollout(container, id.value, commit))

        argoCd.applications[application] = ArgoApplication("Synced", commit.sha, "Healthy", "Succeeded", commit.sha)
        assertTrue(service.promotionRollout(container, id.value, commit).healthy)

        val failed = job.copy(exitCode = 1)
        argoCd.jobContainers[jobKey] = failed
        argoCd.applications[application] = ArgoApplication("OutOfSync", commit.sha, "Healthy", "Failed", commit.sha)
        assertEquals(
            PromotionRollout(migrated = false, healthy = false, failed = true, job = failed),
            service.promotionRollout(container, id.value, commit),
        )
    }

    @Test
    fun `앱 DB를 쓰는 release는 마이그레이션 Job 제한 시간만큼 더 기다린 뒤 실패로 본다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"), ReleaseDatabase("app_3_1", "dev"))

        now = store.now.plusMinutes(22)
        assertEquals(DevDeployStage.IN_PROGRESS, service.devDeployStage(container, id), "Job 제한 600초보다 먼저 끊지 않습니다.")
        now = store.now.plusMinutes(22).plusSeconds(1)
        assertEquals(DevDeployStage.FAILED, service.devDeployStage(container, id))
    }

    @Test
    fun `실패한 앱 DB release를 되돌리면 이전 개발 release 파일을 되살려 개발 주소가 가리키게 한다`() {
        val first = deploymentId(3, 'a')
        val second = deploymentId(3, 'b')
        service.deployDev(container, first, image("a"), ReleaseDatabase("app_3_1", "dev"))
        val firstRelease = checkNotNull(store.files["apps/oil-stock-3/releases/${first.value}/values.yaml"])
        service.deployDev(container, second, image("b"), ReleaseDatabase("app_3_2", "dev"))
        assertNull(store.files["apps/oil-stock-3/releases/${first.value}/values.yaml"], "다음 배포가 이전 개발 release를 지웠습니다.")

        val rollback = checkNotNull(service.rollbackDevRelease(container, second))

        assertEquals(first.value, rollback.release)
        assertEquals(image("a"), rollback.reference)
        assertEquals("deploy: oil-stock-3 개발 배포 실패 되돌리기 ${second.value}", store.commits.last().message)
        assertEquals("dev:\n  release: ${first.value}\n", store.files["apps/oil-stock-3/routing.yaml"])
        assertEquals(firstRelease, store.files["apps/oil-stock-3/releases/${first.value}/values.yaml"])
        assertNull(store.files["apps/oil-stock-3/releases/${second.value}/values.yaml"], "실패한 release는 지워 Job이 다시 뜨지 않습니다.")

        val commits = store.commits.size
        assertNull(service.rollbackDevRelease(container, second), "이미 되돌렸으면 아무것도 하지 않습니다.")
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `이전 개발 release가 없으면 실패한 release만 지우고 개발 주소를 비우며 공개 주소는 그대로 둔다`() {
        val first = deploymentId(3, 'a')
        service.deployDev(container, first, image("a"), ReleaseDatabase("app_3_1", "dev"))

        val rollback = checkNotNull(service.rollbackDevRelease(container, first))

        assertNull(rollback.release)
        assertNull(rollback.reference)
        assertEquals("", store.files["apps/oil-stock-3/routing.yaml"])
        assertTrue(store.files.keys.none { it.startsWith("apps/oil-stock-3/releases/") })

        // 공개 주소가 이전 release를 가리키면 파일이 남아 있어 그대로 개발 주소로 되돌립니다.
        service.deployDev(container, first, image("a"))
        service.promote(container, image("a"))
        val second = deploymentId(3, 'b')
        service.deployDev(container, second, image("b"), ReleaseDatabase("app_3_2", "dev"))
        assertEquals(first.value, service.rollbackDevRelease(container, second)?.release)
        assertEquals("dev:\n  release: ${first.value}\nprod:\n  release: ${first.value}\n", store.files["apps/oil-stock-3/routing.yaml"])
    }

    @Test
    fun `다른 배포가 개발 주소를 바꿨으면 되돌리지 않는다`() {
        val first = deploymentId(3, 'a')
        val second = deploymentId(3, 'b')
        service.deployDev(container, first, image("a"), ReleaseDatabase("app_3_1", "dev"))
        service.deployDev(container, second, image("b"))
        val commits = store.commits.size

        assertNull(service.rollbackDevRelease(container, first))
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `확인용 주소를 다시 켜면 마지막으로 정상 기동한 release를 되살려 띄우고 실패한 release를 지운다`() {
        val good = deploymentId(3, 'a')
        val failed = deploymentId(3, 'b')
        service.deployDev(container, good, image("a"))
        container.startDevelopDeploy(good.value)
        container.recordHealthyDevelopRelease(good.value)
        val goodRelease = checkNotNull(store.files["apps/oil-stock-3/releases/${good.value}/values.yaml"])
        service.deployDev(container, failed, image("b"))
        container.startDevelopDeploy(failed.value)
        container.advanceDevelopDeploy(failed.value, DevelopDeployStatus.FAILED)
        service.setRunning(container, RouteEnv.DEV, running = false)

        val targets = service.restartReleases(container)
        assertEquals(failed.value, targets[RouteEnv.DEV]?.current)
        assertEquals(good.value, targets[RouteEnv.DEV]?.manifest?.release, "지운 release는 그 release를 만든 커밋에서 읽습니다.")

        val restarted = assertNotNull(service.setRunning(container, RouteEnv.DEV, running = true))

        assertEquals(image("a"), restarted.reference)
        assertEquals("deploy: oil-stock-3 dev 재시작 마지막 정상 release ${good.value}", store.commits.last().message)
        assertEquals("dev:\n  release: ${good.value}\n", store.files["apps/oil-stock-3/routing.yaml"])
        assertEquals(goodRelease, store.files["apps/oil-stock-3/releases/${good.value}/values.yaml"])
        assertEquals(setOf(good.value), releaseIds(container))

        // 다시 불러도(리더가 바뀌어 처음 단계부터 다시 실행) 커밋하지 않습니다.
        val commits = store.commits.size
        assertNull(service.setRunning(container, RouteEnv.DEV, running = true))
        assertEquals(commits, store.commits.size)
    }

    @Test
    fun `정상 기동 기록이 없는 앱은 확인용 주소의 release가 실패한 최근 배포이면 재시작할 release가 없다`() {
        val failed = deploymentId(3, 'b')
        service.deployDev(container, failed, image("b"))
        container.startDevelopDeploy(failed.value)
        container.advanceDevelopDeploy(failed.value, DevelopDeployStatus.FAILED)

        assertNull(service.restartReleases(container)[RouteEnv.DEV]?.manifest)
        val commits = store.commits.size
        val error = assertFailsWith<BusinessException> { service.setRunning(container, RouteEnv.DEV, running = true) }
        assertEquals(ErrorCode.RESTART_RELEASE_NOT_FOUND, error.errorCode)
        assertEquals(commits, store.commits.size)
        // 실행 정지는 그대로 합니다.
        service.setRunning(container, RouteEnv.DEV, running = false)
        assertEquals(commits + 1, store.commits.size)
    }

    @Test
    fun `정상 기동 기록이 없는 앱도 확인용 주소의 release가 실패한 배포가 아니면 그 release를 띄운다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"))
        service.promote(container, image("a"))

        val targets = service.restartReleases(container)
        assertEquals(id.value, targets[RouteEnv.DEV]?.manifest?.release)
        assertEquals(id.value, targets[RouteEnv.PROD]?.manifest?.release)
        assertNull(service.setRunning(container, RouteEnv.DEV, running = true), "같은 release면 바꾸지 않습니다.")
        assertTrue(service.restartReleases(static).isEmpty(), "정적 앱은 띄울 pod가 없습니다.")
    }

    @Test
    fun `기동을 기다리는 동안 작업 시작 뒤의 마이그레이션 Job 실패, 동기화 실패, 앱 pod 문제를 찾는다`() {
        val id = deploymentId(3, 'a')
        service.deployDev(container, id, image("a"), ReleaseDatabase("app_3_1", "dev"))
        val since = store.now.plusMinutes(30)
        val application = releaseApplication(container, id)
        val jobKey = "$application/${DeployManifestService.migrationJobName(application)}/migrate"
        assertNull(service.startupFailure(container, RouteEnv.DEV, since))
        assertNull(service.startupFailure(container, RouteEnv.PROD, since), "공개 주소가 없습니다.")

        // 작업 시작 전에 끝난 Job·동기화 실패는 이번 기동의 실패가 아닙니다.
        argoCd.jobContainers[jobKey] = JobContainerState("app-3", "old", since.minusMinutes(5), since.minusMinutes(4), 1)
        argoCd.applications[application] =
            ArgoApplication(
                "OutOfSync",
                "x",
                "Degraded",
                "Failed",
                "x",
                operationStartedAt = since.minusMinutes(5),
                operationMessage = "old",
            )
        assertNull(service.startupFailure(container, RouteEnv.DEV, since))

        argoCd.podProblems[application] = listOf(PodProblem("pod-1", "ImagePullBackOff"))
        assertEquals("앱 pod가 이미지를 받지 못합니다(ImagePullBackOff, pod-1).", service.startupFailure(container, RouteEnv.DEV, since))
        argoCd.podProblems[application] = listOf(PodProblem("pod-1", "CrashLoopBackOff"))
        assertEquals("앱 pod가 계속 다시 시작합니다(CrashLoopBackOff, pod-1).", service.startupFailure(container, RouteEnv.DEV, since))

        argoCd.applications[application] =
            ArgoApplication(
                "OutOfSync",
                "x",
                "Degraded",
                "Failed",
                "x",
                operationStartedAt = since.plusSeconds(10),
                operationMessage = "hook failed",
            )
        assertEquals("Argo CD 동기화가 실패했습니다. hook failed", service.startupFailure(container, RouteEnv.DEV, since))

        argoCd.jobContainers[jobKey] = JobContainerState("app-3", "new", since.plusSeconds(5), since.plusSeconds(20), 1)
        assertEquals("앱 DB 마이그레이션 Job이 실패했습니다(종료 코드 1).", service.startupFailure(container, RouteEnv.DEV, since))
    }

    private fun deploymentId(
        projectId: Long,
        fill: Char,
    ) = DeploymentId.parse("$projectId-${fill.toString().repeat(32)}")!!

    private fun image(
        digestFill: String,
        repository: String = "oil-stock-3",
    ) = "registry.example.com/apps/$repository@sha256:${digestFill.repeat(64)}"

    private fun app(
        id: Long,
        domain: String,
        type: AppType,
    ): App {
        val owner = Member(1, "owner", MemberRole.DEVELOPER, MemberStatus.ACTIVE)
        val template = Template(1, "template", "templates/frontend", TemplateStatus.ACTIVE)
        return App("앱 $id", domain, type, AppCategory.ETC, null, owner, template).apply { this.id = id }
    }
}
