package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.service.AppResourceService
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.sql.Connection

/** 운영 관리의 중단·복구·최종 삭제 내부 계약. 같은 앱의 요청은 DB 세션 잠금으로 직렬화한다. */
@Service
class AppLifecycleService(
    private val jdbc: JdbcTemplate,
    private val apps: AppRepository,
    private val databases: AppDatabaseRepository,
    private val provider: AppDatabaseService,
    private val manifests: DeployManifestService,
    private val resources: AppResourceService,
    private val gitLab: GitLabClient,
    private val purgeResources: AppPurgeResources,
    private val jenkins: JenkinsClient,
    private val dataLake: DataLakeService? = null,
) {
    /** 실행 정지 반영을 확인한 다음 앱 DB의 연결을 닫는다. 확인용 배포나 Argo CD 반영을 기다리는 동안은 409 ERR-SVC-05로 다시 시도하게 한다. */
    fun quiesce(
        appId: Long,
        operationId: Long,
    ) = locked(appId, operationId, setOf("STOP")) { app ->
        jenkins.stopAppPipelines(app.pipelineJobName)
        // 시작 전 대기열 취소에는 웹훅이 없다. 실행 중 빌드가 없다는 Jenkins 확인 뒤 BUILDING만 취소한다.
        jdbc.update("UPDATE app SET develop_deploy_status = 'CANCELED' WHERE app_id = ? AND develop_deploy_status = 'BUILDING'", appId)
        if (app.developDeployStatus == kr.co.gscode.deployment.project.domain.DevelopDeployStatus.BUILDING) {
            app.developDeploymentId?.let {
                app.advanceDevelopDeploy(
                    it,
                    kr.co.gscode.deployment.project.domain.DevelopDeployStatus.CANCELED,
                )
            }
        }
        checkPending(
            jdbc.queryForObject(
                "SELECT develop_deploy_status IN ('BUILDING','DEPLOYING') FROM app WHERE app_id = ?",
                Boolean::class.java,
                appId,
            ) !=
                true,
        ) { "확인용 배포 종료를 기다립니다" }
        checkPending(manifests.isStopped(app)) { "실행 정지가 아직 반영되지 않았습니다" }
        val publicDatabase =
            manifests
                .restartReleases(app)[RouteEnv.PROD]
                ?.manifest
                ?.database
                ?.name
        val expectedBackup = databases.findActive(appId, AppDbEnv.PROD)?.name
        check(publicDatabase == null || expectedBackup == null || publicDatabase == expectedBackup) {
            "공개 release가 이전 공개 DB와 다른 DB를 사용합니다. 실제 사용 데이터와 앱 DB 설정을 확인하기 전에는 삭제하지 않습니다"
        }
        purgeResources.protect(appId, listOfNotNull(app.developImageName, app.deployImageName))
        provider.quiesce(appId)
    }

    /**
     * 이번 중단 작업이 만든 백업을 검증한 뒤에만 DB·역할·접속 수단을 지운다.
     * 운영 관리는 ACTIVE DB만 백업하므로, 만드는 중(CREATING)인 DB만 있으면 백업 없이 지운다.
     * 최종 삭제는 백업 없이 지우는 [purge]를 쓴다.
     */
    fun deleteDatabases(
        appId: Long,
        key: String?,
        operationId: Long,
    ) = locked(appId, operationId, setOf("STOP")) { _ ->
        val live = databases.findLive(appId)
        if (live.any { it.status == AppDatabaseStatus.ACTIVE }) {
            val backup = checkNotNull(key) { "삭제 전에 검증한 백업이 필요합니다" }
            require(backup == "stopped/$appId/$operationId.dump") { "이번 중단 작업의 백업이 아닙니다" }
            provider.verifyBackup(appId, backup)
        }
        if (provider.isEnabled) provider.deleteApp(appId, preserveRetired = true) else check(live.isEmpty()) { "앱 DB 기능이 꺼져 있습니다" }
    }

    /** 배포 정의의 DB 이름을 보존해 같은 이미지가 다시 연결되게 한다. */
    fun restore(
        appId: Long,
        key: String,
        operationId: Long,
    ) = locked(appId, operationId, setOf("RESTART", "RESTORE")) { app ->
        val names = manifests.databaseNames(app)
        check(names.isNotEmpty()) { "복구할 DB 배포 정의가 없습니다" }
        provider.restoreStopped(appId, names, key)
    }

    /**
     * 중지된 앱의 확인용 배포(S15P31A406-399)가 테스트 DB를 만들기 전에, 공개 이력과 상관없이 중지 전 데이터를 중단 백업에서 가져온다(S15P31A406-504).
     * - 공개 주소의 release가 앱 DB를 쓰면, 중지 때 백업하고 지운 공개 DB를 같은 이름으로 되살린다. 테스트 DB는 이 공개 DB를 복제하고,
     *   공개 승인 전환도 이 공개 DB를 복제하므로 승인해도 데이터가 이어진다.
     * - 공개 DB가 없으면(공개 전 앱) 중단 백업은 확인용 DB의 것이므로, 되살릴 DB 없이 그 백업 키를 돌려준다. 테스트 DB를 이 백업으로 만든다.
     * 마지막 중단의 백업(`stopped/`, 운영 관리 재시작이 복원하는 것과 같은 기준)이 없으면 할 일이 없다.
     * 이미 쓰이는(`ACTIVE`) DB는 건너뛰므로 다시 불러도 같고, 재시작의 DB 복원(INT-11)도 되살린 DB를 건너뛴다.
     * 운영 관리 작업과 같은 세션 잠금을 잡고, 그사이 작업이 시작됐으면 ERR-SVC-01이다.
     */
    fun restoreStoppedForDevDeploy(appId: Long): StoppedDataRestore =
        withLock(appId) { app ->
            if (jdbc.queryForObject("SELECT ops_app_current_operation(?)", String::class.java, appId) != null) {
                throw BusinessException(ErrorCode.APP_IN_CLEANUP)
            }
            if (app.status != AppStatus.STOPPED) return@withLock StoppedDataRestore(null)
            val key = stoppedBackupKey(appId) ?: return@withLock StoppedDataRestore(null)
            val name =
                manifests
                    .restartReleases(app)[RouteEnv.PROD]
                    ?.manifest
                    ?.database
                    ?.name ?: return@withLock StoppedDataRestore(key)
            provider.restoreStopped(appId, listOf(name), key)
            StoppedDataRestore(null)
        }

    /** 마지막 중단 작업의 백업이다. 그 뒤 백업으로 복구(RESTORED)했으면 이미 데이터를 되살렸으므로 없다. */
    private fun stoppedBackupKey(appId: Long): String? =
        jdbc
            .queryForList(
                "SELECT CASE WHEN event_type = 'STOPPED' AND backup_key LIKE 'stopped/%' THEN backup_key END " +
                    "FROM lifecycle_event WHERE app_id = ? AND event_type IN ('STOPPED', 'RESTORED') ORDER BY lifecycle_event_id DESC LIMIT 1",
                String::class.java,
                appId,
            ).firstOrNull()

    /** 다른 앱이 재사용하는 저장소는 보존하고 이 앱의 전용 리소스만 영구 삭제한다. */
    fun purge(
        appId: Long,
        operationId: Long,
    ) = locked(appId, operationId, setOf("DISPOSE")) { app -> purgeResources(app) }

    fun purgeForProjectDeletion(app: App) = withLock(checkNotNull(app.id)) { purgeResources(app) }

    private fun purgeResources(app: App) {
        val appId = checkNotNull(app.id)
        jdbc.update("UPDATE publish_request SET status = 'CANCELED', closed_at = now() WHERE app_id = ? AND status = 'PENDING'", appId)
        jenkins.deleteAppJob(app.pipelineJobName)
        resources.removeResources(app)
        purgeResources.removeNamespace(appId)
        if (provider.isEnabled) provider.deleteApp(appId) else check(databases.findLive(appId).isEmpty())
        dataLake?.deleteApp(appId)
        app.repoUrl?.let { path ->
            val referenced =
                jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM app WHERE app_id <> ? AND repo_url = ? AND (status <> 'DISPOSED' OR ops_app_restorable(app_id)))",
                    Boolean::class.java,
                    appId,
                    path,
                ) == true
            if (!referenced) gitLab.deleteProject(path)
        }
        val images =
            jdbc.queryForList("SELECT image_name FROM publish_request WHERE app_id = ?", String::class.java, appId) +
                listOfNotNull(app.developImageName, app.deployImageName)
        purgeResources.removeArtifacts(appId, images.filterNotNull())
        purgeResources.removeFiles(appId, app.pipelineJobName)
    }

    private fun <T> locked(
        appId: Long,
        operationId: Long,
        operations: Set<String>,
        action: (App) -> T,
    ): T =
        withLock(appId) { app ->
            val operation = jdbc.queryForObject("SELECT ops_app_current_operation(?)", String::class.java, appId)
            val current =
                jdbc
                    .queryForList(
                        "SELECT lifecycle_event_id FROM ops_app_running_operation(?)",
                        Long::class.java,
                        appId,
                    ).singleOrNull()
            if (operation !in operations || current != operationId) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
            try {
                action(app)
            } catch (_: org.springframework.dao.TransientDataAccessException) {
                throw AppLifecyclePendingException("DB 잠금 충돌이 끝나기를 기다립니다")
            } catch (e: java.sql.SQLException) {
                if (e.sqlState in setOf("55P03", "40P01", "40001")) throw AppLifecyclePendingException("DB 잠금 충돌이 끝나기를 기다립니다")
                throw e
            }
        }

    /** 앱별 세션 잠금을 잡고 [action]을 실행한다. 운영 관리 작업의 내부 계약과 중지된 앱의 확인용 배포가 같은 잠금으로 직렬화된다. */
    private fun <T> withLock(
        appId: Long,
        action: (App) -> T,
    ): T {
        val dataSource = checkNotNull(jdbc.dataSource)
        return dataSource.connection.use { connection ->
            if (!connection.lock(appId, acquire = true)) throw AppLifecyclePendingException("같은 앱의 작업이 진행 중입니다")
            try {
                action(apps.findById(appId).orElseThrow { BusinessException(ErrorCode.PROJECT_NOT_FOUND) })
            } finally {
                connection.lock(appId, acquire = false)
            }
        }
    }

    private fun Connection.lock(
        appId: Long,
        acquire: Boolean,
    ): Boolean =
        prepareStatement("SELECT ${if (acquire) "pg_try_advisory_lock" else "pg_advisory_unlock"}(1094995020, ?)").use {
            it.setInt(1, Math.toIntExact(appId))
            it.executeQuery().use { rs ->
                rs.next()
                rs.getBoolean(1)
            }
        }
}

/** 중지된 앱의 확인용 배포가 테스트 DB를 만들 방법. [backupKey]가 있으면 테스트 DB를 그 중단 백업으로 만든다(S15P31A406-504). */
data class StoppedDataRestore(
    val backupKey: String?,
)
