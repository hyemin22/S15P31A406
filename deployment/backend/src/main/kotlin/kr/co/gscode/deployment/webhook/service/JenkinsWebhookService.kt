package kr.co.gscode.deployment.webhook.service

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.thumbnail.ThumbnailCaptureService
import kr.co.gscode.deployment.webhook.dto.JenkinsWebhookRequest
import kr.co.gscode.deployment.webhook.dto.PipelineResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * HOOK-01로 받은 파이프라인 결과를 반영합니다. 배포 기록의 원본은 Jenkins라서, 성공한 빌드의 이미지만 앱의 개발 배포 이미지로 기록합니다.
 * 같은 잠금 안에서 그 이미지를 배포 정의 저장소에 커밋해 개발 주소에 배포합니다([DeployManifestService.deployDev]). 커밋에 실패하면
 * ERR-COMMON-07(502)로 응답하고 기록도 되돌리므로, Jenkins가 다시 보냅니다.
 * 같은 웹훅이 다시 와도 같은 값을 쓰므로 결과가 같습니다. 같은 앱의 빌드는 하나씩 실행되므로 앞선 빌드의 웹훅이 나중에 오지 않습니다.
 *
 * 공개 심사 중에는 개발 pod가 심사 대상이므로 바꾸지 않습니다. 심사 중에는 개발 배포를 요청할 수 없지만, 심사 요청 전에 시작한 빌드가
 * 심사 도중 끝날 수 있습니다. 그 이미지는 기록하지 않으며, 심사를 취소하고 다시 배포해야 반영됩니다.
 */
@Service
class JenkinsWebhookService(
    private val appRepository: AppRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val deployManifestService: DeployManifestService,
    private val accessCache: kr.co.gscode.deployment.global.config.AccessCacheNotifications,
    private val thumbnailCapture: ThumbnailCaptureService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 반영할 수 없는 알림(플랫폼이 실행하지 않은 빌드, 없는 앱)은 로그만 남깁니다. Jenkins가 다시 보내지 않도록 성공으로 응답합니다. */
    @Transactional
    fun handle(request: JenkinsWebhookRequest) {
        val requestId = checkNotNull(request.requestId)
        val projectId = checkNotNull(request.projectId)
        log.info(
            "Jenkins 파이프라인 완료 requestId={} projectId={} result={} buildNumber={} durationMs={}",
            requestId,
            projectId,
            request.result,
            request.buildNumber,
            request.durationMs,
        )
        val deploymentId = DeploymentId.parse(requestId)
        if (deploymentId?.projectId != projectId) {
            log.warn("배포 플랫폼이 실행하지 않은 빌드의 알림입니다. requestId={} projectId={}", requestId, projectId)
            return
        }
        if (request.result != PipelineResult.SUCCESS) return
        val imageName = request.imageName ?: return
        // 앱 행을 잠가, 같은 때 들어온 공개 배포 요청(DEP-02)이 확인한 이미지를 바꾸지 않게 합니다.
        val app =
            appRepository.findByIdForUpdate(projectId) ?: run {
                log.warn("알림을 받은 앱이 없습니다. projectId={}", projectId)
                return
            }
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PENDING)) {
            log.warn("공개 심사 중이라 개발 배포 이미지를 바꾸지 않습니다. projectId={} imageName={}", projectId, imageName)
            return
        }
        app.developImageName = imageName
        deployManifestService.deployDev(app, deploymentId, imageName)
        accessCache.appsChanged()
        // 커밋 뒤 Argo CD 반영을 기다렸다가 확인용 주소의 첫 화면을 썸네일로 찍습니다(직접 올린 썸네일이 없을 때만).
        thumbnailCapture.requestAfterCommit(projectId, deploymentId, imageName)
    }
}
