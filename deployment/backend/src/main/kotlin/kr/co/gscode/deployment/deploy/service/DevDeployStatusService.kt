package kr.co.gscode.deployment.deploy.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.argocd.ArgoCdClient
import kr.co.gscode.deployment.argocd.ArgoCdProperties
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.Artifact
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.DevDeployStage
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.DevelopDeployDbStep
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.sampledata.SampleDataService
import kr.co.gscode.deployment.thumbnail.ThumbnailCaptureService
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 앱의 최근 확인용 배포 상태(`app.develop_deploy_status`)를 Jenkins 빌드 결과와 Argo CD 반영 결과로 바꿉니다
 * ([ADR 0031](docs/wiki/02-architecture/adr/0031-dev-deploy-status-summary-in-db.md)).
 *
 * 화면이 다시 읽을 때는 Jenkins·Argo CD를 부르지 않고, 결과를 알리는 쪽이 상태를 바꿉니다.
 * - 빌드 중 → 실패·취소·반영 중: Jenkins 웹훅(HOOK-01)
 * - 반영 중 → 성공·실패: Argo CD 웹훅(HOOK-04). Argo CD는 리비전마다 한 번만 알리므로, 커밋 뒤 Degraded 유예와 시간 초과가 지날 때
 *   이 pod가 한 번씩 다시 확인합니다([recheckReflection]). 재시작하면 잊으므로 그때는 다음 알림이나 배포 취소(DEP-16)가 바로잡습니다.
 * - 실패 → 성공: 반영 판정이 실패로 끝낸 배포가 나중에 Synced·Healthy로 반영되면 Argo CD 웹훅이 바로잡습니다(S15P31A406-372).
 * - 웹훅을 놓친 배포: 배포 취소(DEP-16)가 Jenkins·Argo CD를 한 번 확인해 바로잡습니다.
 *
 * 호출하는 쪽이 앱 행을 잠그고 부릅니다. 상태는 최근 배포 ID가 같고 진행 중일 때만 바뀌므로([App.advanceDevelopDeploy]) 알림이 겹치거나 순서가 바뀌어도 결과가 같습니다.
 *
 * 앱 전용 DB를 켠 앱([DevAppDatabaseSettings])은 빌드가 성공해도 바로 커밋하지 않고 반영 중으로 둔 채 테스트 DB를 먼저 준비합니다
 * ([DevAppDatabaseDeployer], [ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절). 테스트 DB 단계가 release 커밋 전이면
 * 반영 판정을 하지 않고, 반영이 성공·실패로 끝나면 [AppDatabaseDevDeployReflected]를 알려 새 테스트 DB를 바꾸거나 버리게 합니다.
 */
@Service
class DevDeployStatusService(
    private val publishRequestRepository: PublishRequestRepository,
    private val deployManifestService: DeployManifestService,
    private val argoCd: ArgoCdClient,
    private val argoCdProperties: ArgoCdProperties,
    private val accessCache: AccessCacheNotifications,
    private val thumbnailCapture: ThumbnailCaptureService,
    private val appCleanupGuard: AppCleanupGuard,
    private val appRepository: AppRepository,
    private val transactionTemplate: TransactionTemplate,
    private val devAppDatabaseSettings: DevAppDatabaseSettings,
    private val events: ApplicationEventPublisher,
    private val sampleDataService: SampleDataService,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "dev-deploy-recheck").apply { isDaemon = true } }

    /**
     * 끝난 빌드의 결과를 반영합니다. 성공한 빌드의 이미지는 앱의 개발 배포 이미지로 기록하고, 배포 정의 저장소에 커밋해 개발 주소에 배포합니다
     * ([DeployManifestService.deployDev]).
     *
     * 배포 정의에 넣지 못하면(환경 변수 저장소·배포 정의 저장소 오류, ERR-COMMON-07) 이미지를 기록하지 않고 실패로 끝냅니다(S15P31A406-371).
     * 앱 코드 문제가 아니므로 DEP-06·DEP-09는 플랫폼 실패(`platformFailure`)로 보여 줍니다. 예외를 던지지 않으므로 웹훅은 성공으로 응답하고
     * Jenkins는 다시 보내지 않습니다. 환경 변수 목록을 못 읽은 채 배포하면 비밀값 없이 앱이 뜨므로, 변수가 없는 앱이라도 진행하지 않습니다.
     *
     * 커밋했고 Argo CD 반영 알림을 받을 수 있으면 반영 중, 아니면(배포 정의 저장소·Argo CD 웹훅 설정 없음, digest 없는 산출물) 바로 성공입니다.
     * 공개 심사 중에는 개발 pod가 심사 대상이므로 이미지를 바꾸지 않고 빌드만 성공으로 둡니다(DEP-06의 개발 배포 단계 NOT_RUN과 같음).
     * 운영 관리 정리 작업이 진행 중인 앱도 같습니다. 중지 도중에 끝난 빌드가 새 release를 커밋하면 pod가 다시 뜨기 때문입니다([AppCleanupGuard]).
     * 중지를 마친(`STOPPED`) 앱은 확인용 배포를 받으므로 반영합니다(S15P31A406-399). 새 release만 뜨고 공개 주소의 release는 멈춘 채입니다.
     * 사용자가 취소한 최근 배포는 취소 직전에 빌드가 끝났더라도 반영하지 않습니다.
     */
    fun applyBuildResult(
        app: App,
        deploymentId: DeploymentId,
        status: PipelineStatus,
        imageName: String?,
    ) {
        val id = deploymentId.value
        when (status) {
            PipelineStatus.QUEUED, PipelineStatus.IN_PROGRESS -> return
            PipelineStatus.FAILED -> {
                app.advanceDevelopDeploy(id, DevelopDeployStatus.FAILED)
                return
            }
            PipelineStatus.CANCELED -> {
                app.advanceDevelopDeploy(id, DevelopDeployStatus.CANCELED)
                return
            }
            PipelineStatus.SUCCEEDED -> Unit
        }
        if (app.developDeploymentId == id && app.developDeployStatus == DevelopDeployStatus.CANCELED) {
            log.info("취소한 확인용 배포라 빌드 결과를 반영하지 않습니다. projectId={} deploymentId={}", app.id, id)
            return
        }
        if (imageName == null) {
            app.advanceDevelopDeploy(id, DevelopDeployStatus.SUCCEEDED)
            return
        }
        if (publishRequestRepository.existsByAppIdAndStatusIn(checkNotNull(app.id), PublishRequestStatus.IN_REVIEW)) {
            log.warn("공개 심사 중이라 개발 배포 이미지를 바꾸지 않습니다. projectId={} imageName={}", app.id, imageName)
            app.advanceDevelopDeploy(id, DevelopDeployStatus.SUCCEEDED)
            return
        }
        if (appCleanupGuard.isInCleanup(app)) {
            log.warn("운영 관리 정리 작업이 진행 중인 앱이라 개발 배포 이미지를 바꾸지 않습니다. projectId={} imageName={}", app.id, imageName)
            app.advanceDevelopDeploy(id, DevelopDeployStatus.SUCCEEDED)
            return
        }
        if (devAppDatabaseSettings.isOn(app) && deployManifestService.isEnabled && Artifact.parse(imageName) != null) {
            // 테스트 DB를 먼저 준비하고 release를 커밋합니다. 웹훅은 기다리지 않고 바로 응답합니다(ADR 0035 6절).
            if (app.advanceDevelopDeploy(id, DevelopDeployStatus.DEPLOYING)) {
                app.moveDevelopDeployDbStep(id, DevelopDeployDbStep.PREPARE_APP)
                events.publishEvent(AppDatabaseDevDeployRequested(checkNotNull(app.id), deploymentId, imageName))
                log.info("테스트 DB를 준비한 뒤 확인용 배포를 커밋합니다. projectId={} deploymentId={}", app.id, id)
            }
            return
        }
        commitDevRelease(app, deploymentId, imageName, null)
    }

    /**
     * 빌드한 이미지를 배포 정의에 넣어 개발 주소에 배포하고 앱의 개발 배포 이미지로 기록합니다. 앱 DB를 쓰는 배포는 [database]에 테스트 DB를 적습니다.
     * 배포 정의에 넣지 못하면(ERR-COMMON-07) 플랫폼 실패로 끝내고 false입니다. 호출하는 쪽이 앱 행을 잠그고 부릅니다.
     */
    fun commitDevRelease(
        app: App,
        deploymentId: DeploymentId,
        imageName: String,
        database: ReleaseDatabase?,
    ): Boolean {
        val id = deploymentId.value
        // 개발용 샘플 데이터(ADR 0054): 확인용 계정의 샘플 권한을 먼저 맞추고 release에 샘플 값을 적습니다. 권한 맞추기가 실패해도 배포는 계속합니다.
        val sample = sampleDataService.devValues(app)
        if (sample.sharedData != null || sample.dataLake != null) sampleDataService.prepareDev(app)
        val committed =
            try {
                deployManifestService.deployDev(app, deploymentId, imageName, database, sample.sharedData, sample.dataLake)
            } catch (e: BusinessException) {
                if (e.errorCode != ErrorCode.EXTERNAL_SYSTEM_ERROR) throw e
                // 원인(어느 저장소, 오류 코드)은 저장소 구현이 ERROR로 남깁니다. 관리자가 같은 배포를 찾을 수 있게 배포 ID를 함께 남깁니다.
                log.error(
                    "확인용 배포를 배포 정의에 넣지 못해 플랫폼 실패로 끝냅니다. Jenkins가 다시 보내지 않도록 웹훅은 성공으로 응답합니다. projectId={} deploymentId={}",
                    app.id,
                    id,
                )
                app.advanceDevelopDeploy(id, DevelopDeployStatus.FAILED)
                return false
            }
        app.developImageName = imageName
        // Argo CD가 반영 결과를 웹훅으로 알려 줄 수 있을 때만 반영 중으로 둡니다. 알림을 받지 않는 환경에서 반영 중에 머물지 않게 합니다.
        val notified = argoCd.isEnabled && argoCdProperties.webhookToken.isNotBlank()
        val next = if (committed && notified) DevelopDeployStatus.DEPLOYING else DevelopDeployStatus.SUCCEEDED
        // Argo CD 알림을 받지 않는 환경은 반영을 확인할 수 없으므로, 커밋한 release를 정상으로 봅니다.
        if (app.advanceDevelopDeploy(id, next) && committed && next == DevelopDeployStatus.SUCCEEDED) app.recordHealthyDevelopRelease(id)
        accessCache.appsChanged()
        if (next == DevelopDeployStatus.DEPLOYING) recheckAfterCommit(checkNotNull(app.id), deploymentId, database != null)
        // 커밋 뒤 Argo CD 반영을 기다렸다가 확인용 주소의 첫 화면을 썸네일로 찍습니다(직접 올린 썸네일이 없을 때만).
        thumbnailCapture.requestAfterCommit(checkNotNull(app.id), deploymentId, imageName)
        if (next == DevelopDeployStatus.SUCCEEDED) notifyDatabaseReflected(app, deploymentId, true)
        return true
    }

    /**
     * 최근 확인용 배포가 Argo CD에 반영됐는지 DEP-06과 같은 판정([DeployManifestService.devDeployStage])으로 확인합니다.
     * - 반영 중이면 성공·실패로 바꿉니다. 아직 반영 중이면 그대로 둡니다. 배포 정의 저장소나 Argo CD 설정이 없어졌으면 Jenkins 결과대로 성공입니다.
     * - 실패로 끝난 배포가 이제 반영돼 있으면 성공으로 바로잡고 썸네일 자동 촬영을 다시 겁니다. 반영 판정이 실패로 끝낸 배포만 해당합니다.
     *   빌드 실패나 플랫폼 실패는 배포 정의를 커밋하지 않았으므로 판정이 성공이 되지 않습니다.
     */
    fun applyReflection(
        app: App,
        deploymentId: DeploymentId,
    ) {
        val id = deploymentId.value
        if (app.developDeploymentId != id) return
        when (app.developDeployStatus) {
            DevelopDeployStatus.DEPLOYING -> {
                // 테스트 DB를 준비하는 동안은 release를 아직 커밋하지 않았습니다. 앱 DB를 켜는 커밋의 알림으로 끝내지 않습니다.
                if (app.developDeployDbStep in PREPARING_DATABASE) return
                val stage = deployManifestService.devDeployStage(app, deploymentId)
                val next =
                    when (stage) {
                        null, DevDeployStage.SUCCEEDED, DevDeployStage.NOT_DEPLOYED -> DevelopDeployStatus.SUCCEEDED
                        DevDeployStage.FAILED -> DevelopDeployStatus.FAILED
                        DevDeployStage.IN_PROGRESS -> return
                    }
                if (!app.advanceDevelopDeploy(id, next)) return
                // 배포 정의에 넣지 않은 배포(NOT_DEPLOYED)는 확인용 주소에 뜬 적이 없으므로 기록하지 않습니다(S15P31A406-398).
                if (stage == DevDeployStage.SUCCEEDED) app.recordHealthyDevelopRelease(id)
                if (next == DevelopDeployStatus.FAILED) {
                    log.warn("확인용 배포가 Argo CD에 반영되지 않아 실패로 끝냅니다. projectId={} deploymentId={}", app.id, id)
                }
                notifyDatabaseReflected(app, deploymentId, next == DevelopDeployStatus.SUCCEEDED)
            }
            DevelopDeployStatus.FAILED -> {
                // 앱 DB를 쓰는 배포는 실패로 끝낼 때 새 테스트 DB를 지웠으므로, 나중에 반영돼도 성공으로 바로잡지 않습니다.
                if (app.developDeployDbStep != null) return
                if (deployManifestService.devDeployStage(app, deploymentId) != DevDeployStage.SUCCEEDED) return
                if (!app.correctFailedDevelopDeploy(id)) return
                app.recordHealthyDevelopRelease(id)
                log.warn("실패로 기록한 확인용 배포가 반영돼 성공으로 바로잡습니다. projectId={} deploymentId={}", app.id, id)
                app.developImageName?.let { thumbnailCapture.requestAfterCommit(checkNotNull(app.id), deploymentId, it) }
            }
            else -> Unit
        }
    }

    /**
     * 반영 중인 배포를 다시 확인합니다. Argo CD 알림이 오지 않은 채 Degraded 유예나 시간 초과가 지났으면 실패로 끝냅니다.
     * 앱 행을 잠그고, 그사이 끝났거나 다른 배포로 바뀌었으면 아무것도 하지 않습니다. 테스트는 이 함수를 직접 부릅니다.
     */
    fun recheckReflection(
        projectId: Long,
        deploymentId: DeploymentId,
    ) {
        transactionTemplate.executeWithoutResult {
            val app = appRepository.findByIdForUpdate(projectId) ?: return@executeWithoutResult
            if (app.developDeployStatus == DevelopDeployStatus.DEPLOYING) applyReflection(app, deploymentId)
        }
    }

    /** 앱 DB를 쓰는 배포의 반영이 끝났으면 새 테스트 DB를 바꾸거나 버리게 알립니다([DevAppDatabaseDeployer.finish]). */
    private fun notifyDatabaseReflected(
        app: App,
        deploymentId: DeploymentId,
        succeeded: Boolean,
    ) {
        if (app.developDeployDbStep == null) return
        events.publishEvent(AppDatabaseDevDeployReflected(checkNotNull(app.id), deploymentId, succeeded))
    }

    /**
     * 웹훅 트랜잭션이 커밋된 뒤, Degraded 유예와 시간 초과가 지날 때 한 번씩 다시 확인하게 예약합니다. 되돌린 배포는 예약하지 않습니다.
     * 앱 DB를 쓰는 release([usesDatabase])는 마이그레이션 Job 제한 시간만큼 더 기다립니다([DeployManifestService.syncTimeout]).
     */
    private fun recheckAfterCommit(
        projectId: Long,
        deploymentId: DeploymentId,
        usesDatabase: Boolean,
    ) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() {
                    listOf(
                        DeployManifestService.degradedGrace(usesDatabase),
                        DeployManifestService.syncTimeout(usesDatabase),
                    ).forEach { delay ->
                        scheduler.schedule(
                            {
                                try {
                                    recheckReflection(projectId, deploymentId)
                                } catch (e: RuntimeException) {
                                    log.warn("확인용 배포 반영을 다시 확인하지 못했습니다. projectId={} deploymentId={}", projectId, deploymentId, e)
                                }
                            },
                            delay.plus(RECHECK_MARGIN).toMillis(),
                            TimeUnit.MILLISECONDS,
                        )
                    }
                }
            },
        )
    }

    @PreDestroy
    fun shutdown() {
        scheduler.shutdownNow()
    }

    private companion object {
        /** 배포 정의 저장소의 커밋 시각과 이 pod의 시계가 조금 어긋나도 기준 시간이 지난 뒤에 확인하도록 더 기다립니다. */
        val RECHECK_MARGIN: Duration = Duration.ofSeconds(30)

        /** release를 커밋하기 전의 테스트 DB 단계입니다. */
        val PREPARING_DATABASE = setOf(DevelopDeployDbStep.PREPARE_APP, DevelopDeployDbStep.CREATE_DATABASE)
    }
}

/** 앱 DB를 쓰는 확인용 배포의 빌드가 성공해 테스트 DB 준비를 시작합니다. 트랜잭션이 커밋된 뒤 [DevAppDatabaseDeployer]가 받습니다. */
data class AppDatabaseDevDeployRequested(
    val projectId: Long,
    val deploymentId: DeploymentId,
    val imageName: String,
)

/** 앱 DB를 쓰는 확인용 배포의 반영이 성공·실패로 끝났습니다. 트랜잭션이 커밋된 뒤 [DevAppDatabaseDeployer]가 받습니다. */
data class AppDatabaseDevDeployReflected(
    val projectId: Long,
    val deploymentId: DeploymentId,
    val succeeded: Boolean,
)
