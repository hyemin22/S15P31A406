package kr.co.gscode.deployment.appdb

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.FileChange
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.service.AppResourceService
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 실제 플랫폼 DB와 가짜 외부 리소스로 앱 경계·작업 경계·이관 저장소 보존을 검증한다. */
@IntegrationTest
@Transactional
class AppLifecycleServiceTest(
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val apps: AppRepository,
    @Autowired private val databases: AppDatabaseRepository,
    @Autowired private val provider: AppDatabaseService,
    @Autowired private val manifests: DeployManifestService,
    @Autowired private val resources: AppResourceService,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val json: JsonMapper,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val argo: FakeArgoCdClient,
) {
    private val calls = mutableListOf<String>()
    private var namespacePending = false

    /** 켜면 이미지 저장소(ECR) 정리가 외부 오류로 실패한다. */
    private var imagesFail = false
    private var owner = 0L
    private var template = 0L
    private val purge =
        object : AppPurgeResources(AppDbProperties(), jdbc, json, StaticFileProperties(), RuleStorageProperties(), "") {
            override fun protect(
                appId: Long,
                images: List<String>,
            ) {
                calls += "protect $appId"
            }

            override fun removeImages(app: kr.co.gscode.deployment.project.domain.App) {
                if (imagesFail) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }

            override fun removeNamespace(appId: Long) {
                if (namespacePending) throw AppLifecyclePendingException("Argo CD가 앱 자원을 아직 제거하고 있습니다")
                calls += "namespace $appId"
            }

            override fun removeArtifacts(
                appId: Long,
                images: List<String>,
            ) {
                calls += "artifacts $appId"
            }

            override fun removeFiles(
                appId: Long,
                jobName: String,
            ) {
                calls += "files $appId"
            }
        }
    private val jenkins =
        object : JenkinsClient by FakeJenkinsClient() {
            override fun deleteAppJob(appJob: String) {
                calls += "job $appJob"
            }

            override fun stopAppPipelines(appJob: String) = Unit
        }

    private fun service() = AppLifecycleService(jdbc, apps, databases, provider, manifests, resources, gitLab, purge, jenkins)

    @BeforeEach
    fun setup() {
        gitLab.reset()
        owner =
            id(
                "INSERT INTO member(name,email,sso_subject,role) VALUES ('담당자','life@example.com','life-test','DEVELOPER') RETURNING member_id",
            )
        template = id("INSERT INTO template(name,repo_url) VALUES ('fullstack','templates/fullstack') RETURNING template_id")
        calls.clear()
        namespacePending = false
        imagesFail = false
    }

    @Test
    fun `프로젝트 삭제는 앱 DB를 맨 마지막에 지워, 이미지 저장소 정리가 실패하면 앱 DB는 남는다`() {
        val id = app("delete-db-last")
        // 앱 DB 기능이 꺼진 테스트 환경에서는 살아 있는 앱 DB가 있으면 앱 DB 단계에서 멈춘다(IllegalStateException).
        jdbc.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE')", id)
        imagesFail = true

        // 이미지 저장소 정리가 앱 DB 단계보다 먼저 실패한다.
        assertFailsWith<BusinessException> { service().purgeForProjectDeletion(apps.findById(id).orElseThrow()) }

        imagesFail = false
        calls.clear()
        assertFailsWith<IllegalStateException> { service().purgeForProjectDeletion(apps.findById(id).orElseThrow()) }
        // 앱 DB 단계에 오기 전에 나머지 정리가 모두 끝난다.
        assertEquals(listOf("job delete-db-last-$id", "artifacts $id", "files $id"), calls)
    }

    @Test
    fun `기존 공개 주소가 테스트 DB를 잘못 쓰고 있으면 실행 정지 전 사전 점검에서 거절하고 삭제하지 않는다`() {
        val id = app("mismatched-db")
        jdbc.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE'),(?,'DEV','ACTIVE')", id, id)
        val dev = checkNotNull(databases.findActive(id, AppDbEnv.DEV))
        val directory = AppDirectory(apps.findById(id).orElseThrow())
        val release = "$id-a"
        store.reset()
        argo.reset()
        store.enabled = true
        argo.enabled = true
        try {
            val manifest =
                ReleaseManifest(
                    release,
                    "app-$id",
                    image = "registry/apps/test@sha256:${"a".repeat(64)}",
                    replicas = 0,
                    database = ReleaseDatabase(dev.name, "dev"),
                )
            val commit =
                store.commit(
                    "test stop",
                    listOf(
                        FileChange(directory.routingFile, "prod:\n  release: $release\n", null),
                        FileChange(directory.releaseFile(release), manifest.render(), null),
                    ),
                )
            argo.applications[directory.releaseApplication(release)] = ArgoApplication("Synced", commit.sha, "Healthy")
            val operation = operation(id, "STOP_STARTED")
            val rejected = assertFailsWith<BusinessException> { service().precheckStop(id, operation) }
            assertEquals(ErrorCode.APP_DB_BACKUP_TARGET_MISMATCH, rejected.errorCode)
            // 사전 점검을 거치지 않은 지난 작업도 실행 정지 뒤 단계에서 지우지 않는다.
            assertFailsWith<BusinessException> { service().quiesce(id, operation) }
            assertEquals(2, databases.findLive(id).size)
            assertTrue(calls.none { it.startsWith("protect") })
        } finally {
            store.reset()
            argo.reset()
        }
    }

    @Test
    fun `시작 전 빌드가 취소되면 웹훅 없이 BUILDING을 끝내 중단을 진행한다`() {
        val id = app("queued-only")
        jdbc.update(
            "UPDATE app SET type='STATIC_WEBSITE', develop_deploy_status='BUILDING', develop_deployment_id=? WHERE app_id=?",
            "$id-a",
            id,
        )
        service().quiesce(id, operation(id, "STOP_STARTED"))
        assertEquals("CANCELED", jdbc.queryForObject("SELECT develop_deploy_status::text FROM app WHERE app_id=?", String::class.java, id))
    }

    @Test
    fun `프로젝트 삭제는 Namespace 정리를 기다리지 않고 나머지 자원을 지운 뒤 정리기가 이어서 지운다`() {
        val id = app("project-delete")
        namespacePending = true

        service().purgeForProjectDeletion(apps.findById(id).orElseThrow())

        assertEquals(listOf("job project-delete-$id", "artifacts $id", "files $id"), calls)
        jdbc.update("UPDATE app SET status='DISPOSED' WHERE app_id=?", id)
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,detail) VALUES (?,'PURGED',?)",
            id,
            PendingNamespaceCleanup.PROJECT_DELETION,
        )
        val old = app("project-delete-old")
        jdbc.update("UPDATE app SET status='DISPOSED' WHERE app_id=?", old)
        jdbc.update(
            "INSERT INTO lifecycle_event(app_id,event_type,detail,created_at) VALUES (?,'PURGED',?,now() - interval '2 days')",
            old,
            PendingNamespaceCleanup.PROJECT_DELETION,
        )
        namespacePending = false
        calls.clear()

        PendingNamespaceCleanup(jdbc, purge).cleanup()

        assertEquals(listOf("namespace $id"), calls)
    }

    @Test
    fun `정리기는 Namespace 정리를 마친 앱을 다시 부르지 않고, 아직이면 다음 주기에 다시 부른다`() {
        val done = app("cleanup-done")
        val waiting = app("cleanup-waiting")
        listOf(done, waiting).forEach { id ->
            jdbc.update("UPDATE app SET status='DISPOSED' WHERE app_id=?", id)
            jdbc.update(
                "INSERT INTO lifecycle_event(app_id,event_type,detail) VALUES (?,'PURGED',?)",
                id,
                PendingNamespaceCleanup.PROJECT_DELETION,
            )
        }
        val attempts = mutableListOf<Long>()
        val purgeWaiting =
            object : AppPurgeResources(AppDbProperties(), jdbc, json, StaticFileProperties(), RuleStorageProperties(), "") {
                override fun removeNamespace(appId: Long) {
                    attempts += appId
                    if (appId == waiting) throw AppLifecyclePendingException("Argo CD가 앱 자원을 아직 제거하고 있습니다")
                }
            }
        val cleanup = PendingNamespaceCleanup(jdbc, purgeWaiting)

        cleanup.cleanup()
        cleanup.cleanup()

        // 마친 앱은 첫 주기에만, 기다리는 앱은 주기마다 부른다.
        assertEquals(1, attempts.count { it == done })
        assertEquals(2, attempts.count { it == waiting })
    }

    @Test
    fun `최종 삭제는 중단 뒤 새로 생긴 승인 대기 요청도 취소한다`() {
        val id = app("pending-purge")
        jdbc.update("INSERT INTO publish_request(app_id,requester_id,image_name,change_log) VALUES (?,?,'image','test')", id, owner)
        service().purge(id, operation(id, "DISPOSE_STARTED"))
        assertEquals("CANCELED", jdbc.queryForObject("SELECT status::text FROM publish_request WHERE app_id=?", String::class.java, id))
    }

    @Test
    fun `다른 세션의 앱 잠금은 복원을 실패가 아닌 재시도 대기로 돌린다`() {
        val id = app("restore-lock")
        val op = operation(id, "RESTART_STARTED")
        checkNotNull(jdbc.dataSource).connection.use { connection ->
            connection.prepareStatement("SELECT pg_advisory_lock(1094995020, ?)").use {
                it.setInt(1, Math.toIntExact(id))
                it.executeQuery().close()
            }
            try {
                val pending = assertFailsWith<AppLifecyclePendingException> { service().restore(id, "stopped/$id/1.dump", op) }
                assertEquals(ErrorCode.APP_LIFECYCLE_PENDING, pending.errorCode)
                assertTrue(calls.isEmpty())
            } finally {
                connection.prepareStatement("SELECT pg_advisory_unlock(1094995020, ?)").use {
                    it.setInt(1, Math.toIntExact(id))
                    it.executeQuery().close()
                }
            }
        }
    }

    @Test
    fun `지연된 이전 작업 ID로는 새 작업의 DB나 리소스를 지우지 못한다`() {
        val app = app("delayed")
        val operation = operation(app, "DISPOSE_STARTED")
        val failure = assertFailsWith<BusinessException> { service().purge(app, operation - 1) }
        assertEquals(ErrorCode.APP_IN_CLEANUP, failure.errorCode)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `중단 작업의 ID로 최종 삭제를 요청해도 거절한다`() {
        val app = app("wrong-operation")
        val operation = operation(app, "STOP_STARTED")
        assertFailsWith<BusinessException> { service().purge(app, operation) }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `자기 저장소와 전용 리소스만 지우고 앱 감사 행은 보존한다`() {
        val app = app("purge")
        gitLab.addProject("apps/purge")
        service().purge(app, operation(app, "DISPOSE_STARTED"))
        assertNull(gitLab.findProject("apps/purge"))
        assertEquals(listOf("job purge-$app", "namespace $app", "artifacts $app", "files $app"), calls)
        assertTrue(apps.existsById(app))
    }

    @Test
    fun `이관된 새 앱이 쓰는 GitLab 저장소는 이전 앱 최종 삭제에서 보존한다`() {
        val previous = app("previous", "apps/shared")
        val next = app("next", "apps/shared")
        gitLab.addProject("apps/shared")
        service().purge(previous, operation(previous, "DISPOSE_STARTED"))
        assertNotNull(gitLab.findProject("apps/shared"))
        assertTrue(apps.existsById(next))
        assertTrue(calls.none { it.contains(" $next") })
    }

    @Test
    fun `확인용 배포가 끝나기 전이면 쓰기를 막지 않고 다시 시도할 대기로 알린다`() {
        val app = app("quiesce-wait")
        jdbc.update("UPDATE app SET develop_deploy_status = 'DEPLOYING' WHERE app_id = ?", app)
        val pending = assertFailsWith<AppLifecyclePendingException> { service().quiesce(app, operation(app, "STOP_STARTED")) }
        assertEquals(ErrorCode.APP_LIFECYCLE_PENDING, pending.errorCode)
        assertEquals("확인용 배포 종료를 기다립니다", pending.reason)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `백업 키가 없으면 살아 있는 앱 DB를 지우지 않는다`() {
        val app = app("no-backup")
        jdbc.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE')", app)
        assertFailsWith<IllegalStateException> { service().deleteDatabases(app, null, operation(app, "STOP_STARTED")) }
        assertNotNull(databases.findActive(app, AppDbEnv.PROD))
    }

    @Test
    fun `이번 중단 작업이 만든 백업이 아니면 살아 있는 앱 DB를 지우지 않는다`() {
        val app = app("other-backup")
        jdbc.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE')", app)
        val operation = operation(app, "STOP_STARTED")
        for (key in listOf("stopped/$app/${operation - 1}.dump", "backup/$app/old.dump")) {
            assertFailsWith<IllegalArgumentException> { service().deleteDatabases(app, key, operation) }
        }
        assertNotNull(databases.findActive(app, AppDbEnv.PROD))
    }

    @Test
    fun `최종 삭제 작업으로는 백업을 확인하는 DB 삭제를 요청할 수 없다`() {
        val app = app("dispose-db")
        jdbc.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE')", app)
        val operation = operation(app, "DISPOSE_STARTED")
        val failure =
            assertFailsWith<BusinessException> { service().deleteDatabases(app, "stopped/$app/$operation.dump", operation) }
        assertEquals(ErrorCode.APP_IN_CLEANUP, failure.errorCode)
        assertNotNull(databases.findActive(app, AppDbEnv.PROD))
    }

    @Test
    fun `공개 DB가 없는 중지된 앱의 확인용 배포는 테스트 DB를 만들 중단 백업을 받는다`() {
        val app = app("stopped-dev-only")
        val key = "stopped/$app/${operation(app, "STOP_STARTED")}.dump"
        stopped(app, key)
        assertEquals(StoppedDataRestore(key), service().restoreStoppedForDevDeploy(app))
    }

    @Test
    fun `중단 백업이 없거나 그 뒤 복구했거나 중지된 앱이 아니면 테스트 DB를 백업으로 만들지 않는다`() {
        val noBackup = app("stopped-no-backup")
        operation(noBackup, "STOPPED")
        val restored = app("stopped-restored")
        stopped(restored, "stopped/$restored/1.dump")
        jdbc.update("INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'RESTORED','backup/$restored/1.dump')", restored)
        val running = app("running")
        stopped(running, "stopped/$running/1.dump")
        jdbc.update("UPDATE app SET status = 'DEVELOPING' WHERE app_id = ?", running)
        for (app in listOf(noBackup, restored, running)) {
            assertEquals(StoppedDataRestore(null), service().restoreStoppedForDevDeploy(app), "appId=$app")
        }
    }

    private fun stopped(
        appId: Long,
        key: String,
    ) {
        jdbc.update("INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'STOPPED',?)", appId, key)
    }

    private fun app(
        domain: String,
        repo: String = "apps/$domain",
    ): Long =
        id(
            "INSERT INTO app(name,domain,type,category,status,owner_id,template_id,repo_url) " +
                "VALUES (?,?,'FE_BE','ETC','STOPPED',?,?,?) RETURNING app_id",
            domain,
            domain,
            owner,
            template,
            repo,
        )

    private fun operation(
        appId: Long,
        type: String,
    ): Long =
        id(
            "INSERT INTO lifecycle_event(app_id,event_type) VALUES (?,?::lifecycle_event_type) RETURNING lifecycle_event_id",
            appId,
            type,
        )

    private fun id(
        sql: String,
        vararg values: Any,
    ): Long = checkNotNull(jdbc.queryForObject(sql, Long::class.java, *values))
}
