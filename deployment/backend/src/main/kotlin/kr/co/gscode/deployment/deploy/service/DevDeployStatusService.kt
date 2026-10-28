package kr.co.gscode.deployment.deploy.service

import kr.co.gscode.deployment.argocd.ArgoCdClient
import kr.co.gscode.deployment.argocd.ArgoCdProperties
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.DevDeployStage
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.thumbnail.ThumbnailCaptureService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * 앱의 최근 확인용 배포 상태(`app.develop_deploy_status`)를 Jenkins 빌드 결과와 Argo CD 반영 결과로 바꿉니다
 * ([ADR 0031](docs/wiki/02-architecture/adr/0031-dev-deploy-status-summary-in-db.md)).
 *
 * 화면이 다시 읽을 때는 Jenkins·Argo CD를 부르지 않고, 결과를 알리는 쪽이 상태를 바꿉니다.
 * - 빌드 중 → 실패·취소·반영 중: Jenkins 웹훅(HOOK-01)
 * - 반영 중 → 성공·실패: Argo CD 웹훅(HOOK-04)
 * - 웹훅을 놓친 배포: 배포 취소(DEP-16)가 Jenkins·Argo CD를 한 번 확인해 바로잡습니다.
 *
 * 호출하는 쪽이 앱 행을 잠그고 부릅니다. 상태는 최근 배포 ID가 같고 진행 중일 때만 바뀌므로([App.advanceDevelopDeploy]) 알림이 겹치거나 순서가 바뀌어도 결과가 같습니다.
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
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 끝난 빌드의 결과를 반영합니다. 성공한 빌드의 이미지는 앱의 개발 배포 이미지로 기록하고, 배포 정의 저장소에 커밋해 개발 주소에 배포합니다
     * ([DeployManifestService.deployDev]). 커밋에 실패하면 ERR-COMMON-07(502)을 던지고, 호출하는 쪽의 트랜잭션이 기록을 되돌립니다.
     *
     * 커밋했고 Argo CD 반영 알림을 받을 수 있으면 반영 중, 아니면(배포 정의 저장소·Argo CD 웹훅 설정 없음, digest 없는 산출물) 바로 성공입니다.
     * 공개 심사 중에는 개발 pod가 심사 대상이므로 이미지를 바꾸지 않고 빌드만 성공으로 둡니다(DEP-06의 개발 배포 단계 NOT_RUN과 같음).
     * 운영 관리가 중지했거나 정리 작업이 진행 중인 앱도 같습니다. 중지 전에 시작한 빌드가 중지 뒤에 끝나 새 release를 커밋하면 pod가 다시 뜨기 때문입니다([AppCleanupGuard]).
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
        if (publishRequestRepository.existsByAppIdAndStatus(checkNotNull(app.id), PublishRequestStatus.PENDING)) {
            log.warn("공개 심사 중이라 개발 배포 이미지를 바꾸지 않습니다. projectId={} imageName={}", app.id, imageName)
            app.advanceDevelopDeploy(id, DevelopDeployStatus.SUCCEEDED)
            return
        }
        if (appCleanupGuard.isInCleanup(app)) {
            log.warn("운영 관리가 중지했거나 정리 중인 앱이라 개발 배포 이미지를 바꾸지 않습니다. projectId={} imageName={}", app.id, imageName)
            app.advanceDevelopDeploy(id, DevelopDeployStatus.SUCCEEDED)
            return
        }
        app.developImageName = imageName
        val committed = deployManifestService.deployDev(app, deploymentId, imageName)
        // Argo CD가 반영 결과를 웹훅으로 알려 줄 수 있을 때만 반영 중으로 둡니다. 알림을 받지 않는 환경에서 반영 중에 머물지 않게 합니다.
        val notified = argoCd.isEnabled && argoCdProperties.webhookToken.isNotBlank()
        val next = if (committed && notified) DevelopDeployStatus.DEPLOYING else DevelopDeployStatus.SUCCEEDED
        app.advanceDevelopDeploy(id, next)
        accessCache.appsChanged()
        // 커밋 뒤 Argo CD 반영을 기다렸다가 확인용 주소의 첫 화면을 썸네일로 찍습니다(직접 올린 썸네일이 없을 때만).
        thumbnailCapture.requestAfterCommit(checkNotNull(app.id), deploymentId, imageName)
    }

    /**
     * 반영 중인 확인용 배포가 Argo CD에 반영됐는지 DEP-06과 같은 판정([DeployManifestService.devDeployStage])으로 확인해 성공·실패로 바꿉니다.
     * 아직 반영 중이면 그대로 둡니다. 배포 정의 저장소나 Argo CD 설정이 없어졌으면 Jenkins 결과대로 성공입니다.
     */
    fun applyReflection(
        app: App,
        deploymentId: DeploymentId,
    ) {
        val next =
            when (deployManifestService.devDeployStage(app, deploymentId)) {
                null, DevDeployStage.SUCCEEDED, DevDeployStage.NOT_DEPLOYED -> DevelopDeployStatus.SUCCEEDED
                DevDeployStage.FAILED -> DevelopDeployStatus.FAILED
                DevDeployStage.IN_PROGRESS -> return
            }
        app.advanceDevelopDeploy(deploymentId.value, next)
    }
}
