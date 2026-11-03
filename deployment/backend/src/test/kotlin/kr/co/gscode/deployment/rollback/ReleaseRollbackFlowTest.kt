package kr.co.gscode.deployment.rollback

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.approval.AppDatabasePromotionFlowTest
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseDataLake
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.manifest.ReleaseSharedData
import kr.co.gscode.deployment.manifest.RouteTarget
import kr.co.gscode.deployment.manifest.Routing
import kr.co.gscode.deployment.project.repository.AppRepository
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 공개 버전 롤백(DEP-12·13, S15P31A406-56·351)을 실제 PostgreSQL 16에서 봅니다.
 * 앱 DB가 없는 컨테이너 앱은 새 release를 띄운 뒤 주소를 바꾸고, 정적 앱은 주소만 바꿉니다. 실패·중단 복구에서는 지금 공개 버전을 그대로 둡니다.
 * 앱 DB를 쓰는 앱은 백업이 있는 버전만 고를 수 있고, 복원이 실패하면 쓰기 잠금을 풀고 복원 DB를 지웁니다.
 * PG 도구가 없는 경로라 백업 복원은 늘 실패합니다(복원 자체는 `AppDatabaseIntegrationTest`가 CI의 PG 도구로 봅니다).
 *
 * 공개 상태는 확인용 배포·승인을 거치지 않고 DB와 배포 정의에 직접 만듭니다. 비동기 작업은 모았다가 테스트가 차례로 실행합니다.
 */
@IntegrationTest
@Import(AppDatabasePromotionFlowTest.PromotionAppDbConfiguration::class)
class ReleaseRollbackFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val appRepository: AppRepository,
    @Autowired private val appDatabaseService: AppDatabaseService,
    @Autowired private val appDatabaseRepository: AppDatabaseRepository,
    @Autowired private val deployManifestService: DeployManifestService,
    @Autowired private val rollbacker: ReleaseRollbacker,
) {
    private val tasks = CopyOnWriteArrayList<Runnable>()
    private var ownerId = 0L
    private var reviewerId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private var versionA = 0L
    private var versionB = 0L
    private val appJob: String
        get() = "notice-board-$projectId"
    private val currentRelease: String
        get() = "$projectId-${"b".repeat(32)}"

    @BeforeEach
    fun setUp() {
        store.reset()
        argoCd.reset()
        store.enabled = true
        store.now = OffsetDateTime.now()
        argoCd.enabled = true
        tasks.clear()
        rollbacker.dispatch = { tasks += it }
        rollbacker.pollInterval = Duration.ofMillis(10)
        rollbacker.stepTimeout = Duration.ofMillis(300)

        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @AfterEach
    fun cleanUp() {
        rollbacker.dispatch = { it.run() }
        if (projectId != 0L) runCatching { appDatabaseService.deleteApp(projectId) }
        store.reset()
        argoCd.reset()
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
    fun `앱 DB가 없는 컨테이너 앱은 이전 승인 버전으로 새 release를 띄운 뒤 공개 주소를 바꾼다`() {
        operatingApp()
        // 공용 데이터 권한(ADR 0041)은 버전이 아니라 앱의 지금 승인 상태라, 새 release도 지금 공개 release의 값을 이어받습니다.
        store.files["apps/$appJob/releases/$currentRelease/values.yaml"] =
            ReleaseManifest(
                currentRelease,
                "app-$projectId",
                image = image('b'),
                sharedData = ReleaseSharedData("shared_data"),
                dataLake = DATA_LAKE,
            ).render()
        versions(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.currentImageName") { value(image('b')) }
            jsonPath("$.data.appDatabase") { value(false) }
            jsonPath("$.data.blockedReason") { value(null) }
            jsonPath("$.data.versions.length()") { value(1) }
            jsonPath("$.data.versions[0].publishRequestId") { value(versionA) }
            jsonPath("$.data.versions[0].available") { value(true) }
            jsonPath("$.data.rollback") { value(null) }
        }

        rollback(versionA).andExpect {
            status { isAccepted() }
            jsonPath("$.data.status") { value("IN_PROGRESS") }
            jsonPath("$.data.step") { value("DEPLOY") }
            jsonPath("$.data.restoresDatabase") { value(false) }
        }
        val release = rollbackColumn("deployment_id")
        // 롤백 중에는 배포 정의를 바꾸는 다른 요청과 두 번째 롤백을 받지 않습니다.
        dev().andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-17") }
        }
        // 담당자 운영 중지(PROJ-16)도 운영 관리를 부르기 전에 받지 않습니다.
        mockMvc
            .post("/api/v1/projects/$projectId/stop") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"reason": "그만 운영합니다"}"""
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-DEP-17") }
            }
        rollback(versionA).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-17") }
        }
        versions(ownerId).andExpect {
            jsonPath("$.data.blockedReason") { value("이전 버전으로 되돌리는 중입니다.") }
            jsonPath("$.data.rollback.status") { value("IN_PROGRESS") }
        }

        healthyAfterNextCommit(release)
        runTasks()

        assertEquals("SUCCEEDED", rollbackColumn("status::text"))
        assertEquals("SWITCH_ROUTE", rollbackColumn("step::text"))
        assertEquals(image('a'), appColumn("deploy_image_name"))
        assertEquals("OPERATING", appColumn("status::text"))
        val routing = Routing.parse(store.files["apps/$appJob/routing.yaml"])
        assertEquals(release, routing.prod?.release)
        assertEquals(currentRelease, routing.dev?.release, "확인용 주소는 그대로입니다.")
        val manifest = assertNotNull(ReleaseManifest.parse(store.files["apps/$appJob/releases/$release/values.yaml"]))
        assertEquals(image('a'), manifest.image)
        assertNull(manifest.database)
        assertEquals(ReleaseSharedData("shared_data"), manifest.sharedData)
        assertEquals(DATA_LAKE, manifest.dataLake, "Athena·오브젝트 스토리지 권한도 지금 승인 상태라 이어받습니다(ADR 0043).")
        assertTrue(store.files.containsKey("apps/$appJob/releases/$currentRelease/values.yaml"), "확인용 주소가 가리키는 release는 남깁니다.")
        assertEquals(2, store.commits.size, "release 추가와 주소 전환입니다.")

        versions(ownerId).andExpect {
            jsonPath("$.data.currentImageName") { value(image('a')) }
            jsonPath("$.data.versions[0].publishRequestId") { value(versionB) }
            jsonPath("$.data.rollback.status") { value("SUCCEEDED") }
            jsonPath("$.data.rollback.fromImageName") { value(image('b')) }
            jsonPath("$.data.blockedReason") { value(null) }
        }
    }

    @Test
    fun `되돌릴 버전이 뜨지 못하면 새 release를 지우고 지금 공개 버전을 그대로 둔다`() {
        operatingApp()
        rollback(versionA).andExpect { status { isAccepted() } }
        val release = rollbackColumn("deployment_id")
        val next = "commit-${store.commits.size + 1}"
        argoCd.applications[AppDirectory(app()).releaseApplication(release)] =
            ArgoApplication("OutOfSync", next, "Degraded", "Failed", next)
        runTasks()

        assertEquals("FAILED", rollbackColumn("status::text"))
        assertEquals("DEPLOY", rollbackColumn("step::text"))
        assertTrue(checkNotNull(rollbackColumn("error")).startsWith(ReleaseRollbacker.MESSAGE_START_FAILED))
        assertEquals(image('b'), appColumn("deploy_image_name"))
        assertEquals(currentRelease, Routing.parse(store.files["apps/$appJob/routing.yaml"]).prod?.release)
        assertTrue(store.files.keys.none { it.contains("/releases/$release/") }, "뜨지 못한 release는 지웁니다.")
        versions(ownerId).andExpect {
            jsonPath("$.data.blockedReason") { value(null) }
            jsonPath("$.data.rollback.status") { value("FAILED") }
            jsonPath("$.data.rollback.error") { value(startsWith("되돌릴 버전이 뜨지 못했습니다.")) }
        }
    }

    @Test
    fun `정적 앱은 release와 공개 주소를 한 커밋에 바꾸고 이전 공개 release를 지운다`() {
        operatingApp(type = "STATIC_WEBSITE")
        val devRelease = "$projectId-${"d".repeat(32)}"
        store.files["apps/$appJob/routing.yaml"] =
            Routing(dev = RouteTarget(devRelease), prod = RouteTarget(currentRelease, "/$appJob/sha256-${"b".repeat(64)}")).render()
        store.files["apps/$appJob/releases/$devRelease/values.yaml"] =
            ReleaseManifest(devRelease, "app-$projectId", artifact = image('d')).render()

        rollback(versionA).andExpect { status { isAccepted() } }
        val release = rollbackColumn("deployment_id")
        runTasks()

        assertEquals("SUCCEEDED", rollbackColumn("status::text"))
        assertEquals(1, store.commits.size)
        val routing = Routing.parse(store.files["apps/$appJob/routing.yaml"])
        assertEquals(RouteTarget(release, "/$appJob/sha256-${"a".repeat(64)}"), routing.prod)
        assertEquals(image('a'), ReleaseManifest.parse(store.files["apps/$appJob/releases/$release/values.yaml"])?.artifact)
        assertTrue(!store.files.containsKey("apps/$appJob/releases/$currentRelease/values.yaml"), "이전 공개 release는 지웁니다.")
        assertEquals(image('a'), appColumn("deploy_image_name"))
    }

    @Test
    fun `담당자·관리자만 되돌리고, 심사 중이거나 지금 공개 버전이면 받지 않는다`() {
        operatingApp()
        val other = insertMember("other", "DEVELOPER")
        val admin = insertMember("admin", "ADMIN")
        versions(other).andExpect { status { isForbidden() } }
        rollback(versionA, other).andExpect { status { isForbidden() } }
        versions(admin).andExpect { status { isOk() } }

        rollback(versionB).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-19") }
        }
        insertRequest(image('c'), "PENDING", closedAt = null)
        versions(ownerId).andExpect { jsonPath("$.data.blockedReason") { value(containsString("공개 심사 중")) } }
        rollback(versionA, admin).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-18") }
        }
        assertEquals(0, rollbackCount())
    }

    @Test
    fun `앱 DB를 쓰는 앱은 백업이 남은 버전만 고르고, 복원이 실패하면 쓰기 잠금을 풀고 복원 DB를 지운다`() {
        operatingApp()
        val versionC = insertRequest(image('c'), "APPROVED", store.now.minusDays(3))
        appDatabaseService.prepareApp(projectId)
        val prod = appDatabaseService.reserve(projectId, AppDbEnv.PROD, publishRequestId = versionB)
        appDatabaseService.build(prod.id)
        appDatabaseService.activate(prod.id)
        // 버전 A가 쓰던 공개 DB는 B를 공개할 때 백업하고 지웠습니다. C는 앱 DB를 쓰기 전 버전이라 백업이 없습니다.
        val backedUpAt = store.now.minusDays(1)
        jdbcTemplate.update(
            """
            INSERT INTO app_database (app_id, env, status, publish_request_id, backup_key, dropped_at)
            VALUES (?, 'PROD', 'DROPPED', ?, ?, ?)
            """.trimIndent(),
            projectId,
            versionA,
            "backup/$projectId/db/app_${projectId}_old.dump",
            backedUpAt,
        )

        versions(ownerId).andExpect {
            jsonPath("$.data.appDatabase") { value(true) }
            jsonPath("$.data.versions.length()") { value(2) }
            jsonPath("$.data.versions[0].publishRequestId") { value(versionA) }
            jsonPath("$.data.versions[0].available") { value(true) }
            jsonPath("$.data.versions[0].backupCreatedAt") { exists() }
            jsonPath("$.data.versions[1].publishRequestId") { value(versionC) }
            jsonPath("$.data.versions[1].available") { value(false) }
            jsonPath("$.data.versions[1].unavailableReason") { value(containsString("백업")) }
        }
        rollback(versionC).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-19") }
        }

        // 앱 DB를 쓰는 앱은 데이터가 사라진다는 사용자 확인이 있어야 합니다(포털 확인 창·MCP 도구 공통).
        rollback(versionA, confirmDataLoss = null).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
            jsonPath("$.error.fields[0].field") { value("confirmDataLoss") }
        }
        rollback(versionA, confirmDataLoss = false).andExpect { status { isBadRequest() } }
        assertEquals(0, rollbackCount())

        rollback(versionA).andExpect {
            status { isAccepted() }
            jsonPath("$.data.step") { value("RESERVE_SPACE") }
            jsonPath("$.data.restoresDatabase") { value(true) }
        }
        assertEquals("backup/$projectId/db/app_${projectId}_old.dump", rollbackColumn("backup_key"))
        runTasks()

        assertEquals("FAILED", rollbackColumn("status::text"))
        assertEquals("RESTORE", rollbackColumn("step::text"))
        assertEquals(ReleaseRollbacker.MESSAGE_RESTORE_FAILED, rollbackColumn("error"))
        assertTrue(writeGranted(), "실패하면 쓰기 잠금을 풉니다.")
        assertEquals(AppDatabaseStatus.ACTIVE, appDatabaseRepository.get(prod.id).status, "공개 DB는 그대로입니다.")
        val restored = assertNotNull(appDatabaseRepository.findByDeployment(rollbackColumn("deployment_id"), AppDbEnv.PROD))
        assertEquals(AppDatabaseStatus.DROPPED, restored.status, "복원하다 만 DB는 지워 예약을 돌려줍니다.")
        assertEquals(0, databaseExists(restored.name))
        assertEquals(0, store.commits.size, "배포 정의는 바꾸지 않았습니다.")
        assertEquals(image('b'), appColumn("deploy_image_name"))
    }

    @Test
    fun `다시 뜨면 주소 전환 전에 멈춘 롤백은 실패로 끝내고, 전환 단계면 이어서 끝낸다`() {
        operatingApp()
        rollback(versionA).andExpect { status { isAccepted() } }
        tasks.clear() // 작업을 시작하기 전에 멈춘 것으로 둡니다.
        val first = rollbackColumn("deployment_id")
        deployManifestService.addRollbackRelease(app(), first, image('a'), null)
        rollbacker.recover()
        runTasks()
        assertEquals("FAILED", rollbackColumn("status::text"))
        assertEquals(ReleaseRollbacker.MESSAGE_INTERRUPTED, rollbackColumn("error"))
        assertTrue(store.files.keys.none { it.contains("/releases/$first/") }, "띄우던 release는 지웁니다.")
        assertEquals(image('b'), appColumn("deploy_image_name"))

        rollback(versionA).andExpect { status { isAccepted() } }
        tasks.clear()
        val second = rollbackColumn("deployment_id")
        deployManifestService.addRollbackRelease(app(), second, image('a'), null)
        jdbcTemplate.update("UPDATE app_rollback SET step = 'SWITCH_ROUTE' WHERE deployment_id = ?", second)
        rollbacker.recover()
        runTasks()
        assertEquals("SUCCEEDED", rollbackColumn("status::text"))
        assertEquals(second, Routing.parse(store.files["apps/$appJob/routing.yaml"]).prod?.release)
        assertEquals(image('a'), appColumn("deploy_image_name"))
    }

    /** 운영 중인 앱(공개 버전 B)과 승인 요청 A(이틀 전)·B(어제)를 만듭니다. 개발·공개 주소는 B의 release를 가리킵니다. */
    private fun operatingApp(type: String = "FE_BE") {
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, status)
                VALUES ('공지 게시판', '$type', 'DASHBOARD', $ownerId, $templateId, 'notice-board', 'gscode-apps/notice-board', 'OPERATING')
                RETURNING app_id
                """.trimIndent(),
            )
        jdbcTemplate.update(
            "UPDATE app SET deploy_image_name = ?, develop_image_name = ? WHERE app_id = ?",
            image('b'),
            image('b'),
            projectId,
        )
        versionA = insertRequest(image('a'), "APPROVED", store.now.minusDays(2))
        versionB = insertRequest(image('b'), "APPROVED", store.now.minusDays(1))
        val static = type == "STATIC_WEBSITE"
        store.files["apps/$appJob/routing.yaml"] = Routing(dev = RouteTarget(currentRelease), prod = RouteTarget(currentRelease)).render()
        store.files["apps/$appJob/releases/$currentRelease/values.yaml"] =
            if (static) {
                ReleaseManifest(currentRelease, "app-$projectId", artifact = image('b')).render()
            } else {
                ReleaseManifest(currentRelease, "app-$projectId", image = image('b')).render()
            }
    }

    private fun insertRequest(
        imageName: String,
        status: String,
        closedAt: OffsetDateTime?,
    ): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, reviewer_id, closed_at)
            VALUES (?, ?, ?, '변경 내용', ?::publish_request_status, ?, ?) RETURNING publish_request_id
            """.trimIndent(),
            projectId,
            ownerId,
            imageName,
            status,
            if (closedAt == null) null else reviewerId,
            closedAt,
        )

    /** 다음 커밋(롤백 release 추가) 뒤에 그 release Application이 동기화를 마치고 Healthy인 것으로 둡니다. */
    private fun healthyAfterNextCommit(release: String) {
        val next = "commit-${store.commits.size + 1}"
        argoCd.applications[AppDirectory(app()).releaseApplication(release)] = ArgoApplication("Synced", next, "Healthy", "Succeeded", next)
    }

    private fun versions(memberId: Long): ResultActionsDsl = mockMvc.get("/api/v1/projects/$projectId/versions") { auth(memberId) }

    /** 포털처럼 「데이터가 사라짐」 확인을 함께 보냅니다. 앱 DB가 없는 앱은 서버가 이 값을 보지 않습니다. */
    private fun rollback(
        targetVersion: Long,
        memberId: Long = ownerId,
        confirmDataLoss: Boolean? = true,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/rollback") {
            auth(memberId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"targetVersion": $targetVersion, "confirmDataLoss": $confirmDataLoss}"""
        }

    private fun dev() =
        mockMvc.post("/api/v1/projects/$projectId/deployments/dev") {
            auth(ownerId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"gitRef": "main"}"""
        }

    /** 모은 비동기 작업을 차례로 실행합니다. */
    private fun runTasks() {
        while (tasks.isNotEmpty()) tasks.removeAt(0).run()
    }

    private fun MockHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    private fun app() = checkNotNull(appRepository.findById(projectId).orElse(null))

    private fun image(digit: Char) = "registry.example.com/apps/notice-board-$projectId@sha256:${digit.toString().repeat(64)}"

    /** 가장 최근 롤백의 열입니다. */
    private fun rollbackColumn(column: String): String =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT $column FROM app_rollback WHERE app_id = ? ORDER BY app_rollback_id DESC LIMIT 1",
                String::class.java,
                projectId,
            ),
        )

    private fun rollbackCount(): Int =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM app_rollback WHERE app_id = ?", Int::class.java, projectId))

    private fun appColumn(column: String): String? =
        jdbcTemplate.queryForObject("SELECT $column FROM app WHERE app_id = ?", String::class.java, projectId)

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

    private fun queryForId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private companion object {
        val DATA_LAKE = ReleaseDataLake("us-east-2", "gscode-app-1", "gscode_data", "s3://gscode-athena-results-1/app-1/")
    }
}
