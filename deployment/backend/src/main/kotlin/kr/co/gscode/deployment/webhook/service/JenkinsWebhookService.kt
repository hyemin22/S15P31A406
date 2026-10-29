package kr.co.gscode.deployment.webhook.service

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.service.DevDeployStatusService
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.webhook.dto.JenkinsWebhookRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * HOOK-01로 받은 파이프라인 결과를 반영합니다. 배포 기록의 원본은 Jenkins라서, 성공한 빌드의 이미지만 앱의 개발 배포 이미지로 기록하고
 * 앱의 최근 확인용 배포 상태를 바꿉니다([DevDeployStatusService.applyBuildResult]).
 * 같은 잠금 안에서 그 이미지를 배포 정의 저장소에 커밋해 개발 주소에 배포합니다. 환경 변수 저장소·배포 정의 저장소 오류로 배포 정의에 넣지 못하면
 * 다시 보내도 같은 오류가 나기 쉬우므로 확인용 배포를 플랫폼 실패로 끝내고 성공으로 응답해, Jenkins가 다시 보내지 않게 합니다(S15P31A406-371).
 * 그 밖의 오류(DB 등)는 오류로 응답하고 기록을 되돌리므로 Jenkins가 다시 보냅니다.
 * 같은 웹훅이 다시 와도 같은 값을 쓰므로 결과가 같습니다. 같은 앱의 빌드는 하나씩 실행되므로 앞선 빌드의 웹훅이 나중에 오지 않습니다.
 *
 * 공개 심사 중에는 개발 pod가 심사 대상이므로 바꾸지 않습니다. 심사 중에는 개발 배포를 요청할 수 없지만, 심사 요청 전에 시작한 빌드가
 * 심사 도중 끝날 수 있습니다. 그 이미지는 기록하지 않으며, 심사를 취소하고 다시 배포해야 반영됩니다.
 * 운영 관리가 중지했거나 정리 작업이 진행 중인 앱도 같은 이유로 기록하지 않습니다. 재시작한 뒤 다시 배포해야 반영됩니다.
 */
@Service
class JenkinsWebhookService(
    private val appRepository: AppRepository,
    private val devDeployStatusService: DevDeployStatusService,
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
        // 앱 행을 잠가, 같은 때 들어온 공개 배포 요청(DEP-02)·배포 취소(DEP-16)와 엇갈리지 않게 합니다.
        val app =
            appRepository.findByIdForUpdate(projectId) ?: run {
                log.warn("알림을 받은 앱이 없습니다. projectId={}", projectId)
                return
            }
        devDeployStatusService.applyBuildResult(app, deploymentId, checkNotNull(request.result).pipelineStatus, request.imageName)
    }
}
