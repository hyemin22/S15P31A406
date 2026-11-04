package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.deploy.service.DevAppDatabaseSettings
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.manifest.isStatic
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.dto.RestartBlockerResponse
import kr.co.gscode.deployment.project.dto.StartupFailureResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/**
 * 운영 관리 재시작의 점검을 맡는 내부 API입니다(S15P31A406-398). 재시작 전에 띄울 수 없는 환경을 찾고, 기동을 기다리는 동안 실패 원인을 찾습니다.
 * 재시작은 확인용 주소를 마지막으로 정상 기동한 release로 띄웁니다([DeployManifestService.restartReleases]).
 */
@Service
class RestartCheckService(
    private val appRepository: AppRepository,
    private val deployManifestService: DeployManifestService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val jenkinsClient: JenkinsClient,
    private val gitLabClient: GitLabClient,
    private val jdbc: JdbcTemplate,
) {
    /**
     * 재시작하면 띄울 release를 환경마다 점검하고, 띄울 수 없는 이유와 할 일을 돌려줍니다. 비어 있으면 재시작할 수 있습니다.
     * - 확인용 주소에 정상 기동한 release가 없습니다.
     * - 앱 DB를 쓰는 release인데 그 DB(테스트 DB·공개 DB)가 지금 쓰이는(`ACTIVE`) DB가 아닙니다. 마이그레이션 Job이 지운 DB를 향해 끝나지 않습니다.
     *   단, 마지막 중단에 중단 백업이 있고 그 DB가 중단 때 지운(`DROPPED`)·복원하다 멈춘(`CREATING`) DB면 재시작의 DB 복원 단계가 되살리므로 막지 않습니다(ADR 0039).
     * - 앱 DB를 쓰는 release인데 그 release를 빌드한 커밋의 `gscode.yaml`이 마이그레이션 전용 실행을 지원하지 않거나, 커밋을 찾지 못해 확인할 수 없습니다.
     *   지원하지 않는 이미지는 마이그레이션 Job에서 웹 서버가 떠 끝나지 않습니다(ADR 0035 4·16절).
     * - 관리자가 중단한 앱인데, 확인용 주소에서 띄울 정상 release가 중단 뒤에 시작한 확인용 배포가 아닙니다(S15P31A406-399).
     *   관리자가 문제를 보고 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시킨 뒤에 재시작합니다. 자동 중단(미접속)은 해당하지 않습니다.
     * - 공개 승인한 앱 DB를 전환하는 중(`PROMOTING`)입니다. 재시작의 DB 복원이 전환이 만드는 공개 DB를 덮어쓰지 않게 합니다(S15P31A406-506).
     *
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01), Jenkins·GitLab·배포 정의 저장소를 읽지 못했을 때 (502, ERR-COMMON-07)
     */
    @Transactional(readOnly = true)
    fun check(projectId: Long): List<RestartBlockerResponse> {
        val app = findApp(projectId)
        val appId = checkNotNull(app.id)
        val stopBackup by lazy { hasStopBackup(appId) }
        val releases = deployManifestService.restartReleases(app)
        val adminStop = adminStopBlocker(app, releases[RouteEnv.DEV]?.manifest)
        val promoting =
            RestartBlockerResponse(
                RouteEnv.PROD,
                "공개 승인한 앱 DB를 전환하는 중입니다.",
                "전환이 끝난 뒤 앱 상태를 확인해야 합니다.",
            ).takeIf { isPromoting(appId) }
        return listOfNotNull(promoting, adminStop) +
            releases.flatMap { (env, target) ->
                val manifest =
                    target.manifest
                        ?: return@flatMap listOf(
                            if (env == RouteEnv.PROD) {
                                RestartBlockerResponse(env, "공개 주소의 release(${target.current}) 파일이 없습니다.", "확인용 배포와 공개 요청을 다시 해야 합니다.")
                            } else {
                                RestartBlockerResponse(
                                    env,
                                    "확인용 주소에서 정상으로 뜬 release가 없습니다(지금 release ${target.current}는 실패한 확인용 배포입니다).",
                                    "확인용 배포를 다시 해야 합니다.",
                                )
                            },
                        )
                val database = manifest.database ?: return@flatMap emptyList()
                val dbLabel = if (env == RouteEnv.PROD) "공개 DB" else "테스트 DB"
                listOfNotNull(
                    RestartBlockerResponse(
                        env,
                        "release ${manifest.release}가 쓰는 $dbLabel(${database.name})가 없습니다.",
                        if (env == RouteEnv.PROD) "확인용 배포와 공개 요청을 다시 해야 합니다." else "확인용 배포를 다시 해 테스트 DB를 새로 만들어야 합니다.",
                    ).takeUnless { usable(appDatabaseRepository.findByName(appId, database.name)?.status, stopBackup) },
                    migrateOnlyBlocker(app, env, manifest),
                )
            }
    }

    /**
     * 재시작·복구가 기동을 기다리는 동안 [env] 주소의 release에서 기다려도 풀리지 않는 실패 원인입니다([DeployManifestService.startupFailure]).
     *
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01), 배포 정의 저장소·Argo CD를 읽지 못했을 때 (502, ERR-COMMON-07)
     */
    @Transactional(readOnly = true)
    fun startupFailure(
        projectId: Long,
        env: RouteEnv,
        since: OffsetDateTime,
    ): StartupFailureResponse = StartupFailureResponse(deployManifestService.startupFailure(findApp(projectId), env, since))

    private fun isPromoting(appId: Long): Boolean =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM publish_request WHERE app_id = ? AND status = 'PROMOTING')",
            Boolean::class.java,
            appId,
        ) == true

    /** 띄울 release의 DB가 지금 쓰이거나, 중단 백업으로 재시작이 복원할 DB인지 봅니다. */
    private fun usable(
        status: AppDatabaseStatus?,
        stopBackup: Boolean,
    ): Boolean = status == AppDatabaseStatus.ACTIVE || (stopBackup && status in RESTORABLE)

    /** 마지막 중단 기록에 중단 백업이 있는지 봅니다. 운영 관리가 재시작 때 복원하는 백업과 같은 기준입니다(그 뒤 복구했으면 없음). */
    private fun hasStopBackup(appId: Long): Boolean =
        jdbc
            .queryForList(
                "SELECT backup_key FROM lifecycle_event WHERE app_id = ? AND event_type IN ('STOPPED', 'RESTORED') " +
                    "ORDER BY lifecycle_event_id DESC LIMIT 1",
                String::class.java,
                appId,
            ).firstOrNull()
            ?.startsWith("stopped/") == true

    /**
     * 관리자가 중단한 앱이면, 확인용 주소에서 띄울 정상 release([healthy], 정적 앱은 마지막 정상 확인용 배포)의 빌드를 중단을 마친 뒤에 시작했는지 봅니다(S15P31A406-399).
     * 확인용 배포 요청(DEP-01)은 중단 작업 중에 받지 않으므로, 중단을 마친 뒤에 시작한 빌드는 담당자가 중단 뒤에 고친 배포입니다.
     * 띄울 정상 release가 없는 앱은 release 점검이 알려 주므로 넘기고, 빌드 기록을 찾지 못하면 확인할 수 없어 막습니다.
     */
    private fun adminStopBlocker(
        app: App,
        healthy: ReleaseManifest?,
    ): RestartBlockerResponse? {
        val stoppedAt = adminStoppedAt(checkNotNull(app.id)) ?: return null
        val release = healthy?.release ?: app.developHealthyDeploymentId.takeIf { app.type.isStatic }
        if (release == null && !app.type.isStatic) return null
        val startedAt = release?.let { jenkinsClient.findRun(app.pipelineJobName, it)?.startedAt }
        if (startedAt?.isAfter(stoppedAt) == true) return null
        return RestartBlockerResponse(
            RouteEnv.DEV,
            "관리자가 중단한 뒤 확인용 주소에서 정상으로 뜬 확인용 배포가 없습니다.",
            "담당자가 문제를 고쳐 확인용 배포를 성공시킨 뒤 재시작해야 합니다.",
        )
    }

    /** 마지막 중단을 관리자가 했으면 중단을 마친 시각입니다. 자동 중단이거나 그 뒤 백업으로 복구(RESTORED)했으면 null입니다. */
    private fun adminStoppedAt(appId: Long): OffsetDateTime? =
        jdbc
            .query(
                "SELECT event_type::text, actor_id, created_at FROM lifecycle_event " +
                    "WHERE app_id = ? AND event_type IN ('STOPPED', 'RESTORED') ORDER BY lifecycle_event_id DESC LIMIT 1",
                { rs, _ ->
                    rs.getObject("created_at", OffsetDateTime::class.java).takeIf {
                        rs.getString("event_type") == "STOPPED" && rs.getObject("actor_id") != null
                    }
                },
                appId,
            ).firstOrNull()

    private fun migrateOnlyBlocker(
        app: App,
        env: RouteEnv,
        manifest: ReleaseManifest,
    ): RestartBlockerResponse? {
        // 같은 release의 빌드인지 결과 파일의 이미지로 한 번 더 확인합니다.
        val commit =
            jenkinsClient
                .findRun(app.pipelineJobName, manifest.release)
                ?.report
                ?.takeIf { it.imageName == manifest.reference }
                ?.commitSha
                ?.takeIf { it.isNotBlank() }
        val repoPath = app.repoUrl
        if (commit == null || repoPath == null) {
            return RestartBlockerResponse(
                env,
                "release ${manifest.release}를 빌드한 커밋을 찾지 못해 앱 DB 마이그레이션 전용 실행을 지원하는지 확인할 수 없습니다.",
                "확인용 배포를 다시 해야 합니다.",
            )
        }
        if (DevAppDatabaseSettings.supportsMigrateOnly(
                gitLabClient.readFile(repoPath, commit, DevAppDatabaseSettings.MANIFEST_PATH),
            )
        ) {
            return null
        }
        return RestartBlockerResponse(
            env,
            "release ${manifest.release}의 이미지는 앱 DB 마이그레이션 전용 실행을 지원하지 않습니다" +
                "(gscode.yaml에 capabilities: [${DevAppDatabaseSettings.MIGRATE_ONLY_CAPABILITY}] 없음).",
            "저장소를 표준 템플릿으로 갱신한 뒤 확인용 배포를 다시 해야 합니다.",
        )
    }

    private fun findApp(projectId: Long): App =
        appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed } ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)

    private companion object {
        /** 중단 백업으로 복원할 수 있는 DB 상태([kr.co.gscode.deployment.appdb.AppDatabaseService.restoreStopped]와 같음) */
        val RESTORABLE = setOf(AppDatabaseStatus.DROPPED, AppDatabaseStatus.CREATING)
    }
}
