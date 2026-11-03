package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/** 중단 앱의 최종 삭제. 일부 리소스를 이미 지웠어도 같은 작업을 재시도하며, 모두 지운 뒤에만 DISPOSED·PURGED를 남긴다. */
@Component
class DisposeProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)
    override val operation = Operation.DISPOSE
    override val steps =
        listOf(
            OperationStep("DELETE_RESOURCES") { operation ->
                log.callStep(operation, "앱 전용 리소스를 모두 삭제하지 못했습니다", { StepResult.Retry(it) }) {
                    deploymentRuntimeClient.purgeApp(operation.appId, operation.startedEventId)
                }
            },
        )

    override fun complete(operation: RunningOperation): Completion {
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.DISPOSED)
        val app = checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }
        notificationSender.send(
            NotificationMessage.forApp(
                NotificationMessage.title("삭제", app.name),
                "저장소·이미지·백업과 앱 전용 리소스를 삭제했습니다. 복구할 수 없습니다.",
                operation.appId,
            ),
            // 삭제는 담당자만 받는다. 관리자는 운영 관리 화면으로 본다(S15P31A406-444).
            NotificationRecipients(owners = listOf(app.owner)),
        )
        return Completion(purged = true)
    }
}
