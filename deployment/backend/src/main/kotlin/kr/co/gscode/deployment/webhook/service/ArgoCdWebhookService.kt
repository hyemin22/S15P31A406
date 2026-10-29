package kr.co.gscode.deployment.webhook.service

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.service.DevDeployStatusService
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.webhook.dto.ArgoCdWebhookRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * HOOK-04로 받은 사용자 앱 Application의 상태 변화를 반영합니다. 반영 중인 최근 확인용 배포의 release·주소 Application이면
 * DEP-06과 같은 판정으로 성공·실패를 정합니다([DevDeployStatusService.applyReflection]). 실패로 끝난 최근 배포가 이제 반영돼 있으면 성공으로 바로잡습니다.
 *
 * 알림 본문의 상태는 믿지 않고 Argo CD를 다시 읽으므로, 알림이 겹치거나 순서가 바뀌거나 지난 커밋의 알림이 와도 결과가 같습니다.
 * 커밋 직후 주소 Application의 Degraded·OutOfSync 알림처럼 일시적인 상태로는 실패를 확정하지 않습니다(S15P31A406-372).
 * 배포 정의 저장소에 커밋할 때마다 모든 앱의 Application이 알림을 보내므로, 반영 중이나 실패가 아닌 앱은 바로 넘깁니다.
 */
@Service
class ArgoCdWebhookService(
    private val appRepository: AppRepository,
    private val devDeployStatusService: DevDeployStatusService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 반영할 수 없는 알림(플랫폼 앱이 아닌 Application, 없는 앱, 지난 배포)은 넘깁니다. Argo CD가 다시 보내지 않도록 성공으로 응답합니다. */
    @Transactional
    fun handle(request: ArgoCdWebhookRequest) {
        val name = checkNotNull(request.application)
        val projectId = AppDirectory.projectIdOf(name) ?: return
        // 앱 행을 잠가, 같은 때 들어온 Jenkins 웹훅(HOOK-01)·새 배포 요청(DEP-01)과 엇갈리지 않게 합니다.
        val app = appRepository.findByIdForUpdate(projectId) ?: return
        if (app.developDeployStatus != DevelopDeployStatus.DEPLOYING && app.developDeployStatus != DevelopDeployStatus.FAILED) return
        val deploymentId = app.developDeploymentId?.let(DeploymentId::parse) ?: return
        val directory = AppDirectory(app)
        if (name != directory.releaseApplication(deploymentId.value) && name != directory.routingApplication) return
        // 실패로 끝난 앱은 커밋마다 알림이 오므로 바로잡을 때만 남깁니다([DevDeployStatusService.applyReflection]).
        if (app.developDeployStatus == DevelopDeployStatus.DEPLOYING) {
            log.info(
                "Argo CD 반영 알림 application={} revision={} sync={} health={} deploymentId={}",
                name,
                request.revision,
                request.syncStatus,
                request.healthStatus,
                deploymentId,
            )
        }
        devDeployStatusService.applyReflection(app, deploymentId)
    }
}
