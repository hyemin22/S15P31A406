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
            OperationStep("CHECK_PROMOTION", ::checkPromotion),
            OperationStep("DELETE_RESOURCES") { operation ->
                log.callStep(operation, "앱 전용 리소스를 모두 삭제하지 못했습니다", { StepResult.Retry(it) }) {
                    deploymentRuntimeClient.purgeApp(operation.appId, operation.startedEventId)
                }
            },
        )

    /**
     * 중단 앱을 공개 승인해 앱 DB를 전환하는 중(`PROMOTING`)이면 자원을 지우기 전에 실패로 닫는다(S15P31A406-525).
     * 전환이 끝나면 앱이 다시 운영되므로 지우지 않아야 한다. 중단·재시작의 전환 확인과 같은 계약이다.
     * 삭제 작업이 시작된 뒤에는 배포 플랫폼이 승인을 거절하므로 새 전환이 생기지 않는다.
     */
    private fun checkPromotion(operation: RunningOperation): StepResult {
        if (appRuntimeRepository.findOpenReviewStatus(operation.appId) == PROMOTING) return StepResult.Fail(PROMOTING_FAILURE)
        // 작업 시작은 전환 중이면 거절하지만(OperationStarter), 리더 교체 등으로 늦게 실행될 때를 대비해 지금 상태를 다시 본다.
        // 공개 승인이 반영되어 다시 운영 중이 된 앱은 지우지 않는다(S15P31A406-526).
        val status =
            entityManager
                .createNativeQuery("SELECT status::text FROM app WHERE app_id = :appId")
                .setParameter("appId", operation.appId)
                .resultList
                .singleOrNull() as String?
        if (status != null && AppStatus.valueOf(status) !in Operation.DISPOSE.startableFrom) return StepResult.Fail(REOPENED_FAILURE)
        return StepResult.Next
    }

    override fun complete(operation: RunningOperation): Completion {
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.DISPOSED)
        val app = checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }
        notificationSender.send(
            NotificationMessage.forApp(
                NotificationMessage.title("삭제", app.name),
                "앱을 삭제했습니다.",
                operation.appId,
            ),
            // 삭제는 담당자만 받는다. 관리자는 운영 관리 화면으로 본다(S15P31A406-444).
            NotificationRecipients(owners = listOf(app.owner)),
        )
        return Completion(purged = true)
    }

    private companion object {
        const val PROMOTING = "PROMOTING"
        const val PROMOTING_FAILURE = "공개 승인한 앱 DB를 전환하는 중이라 삭제할 수 없습니다. 전환이 끝난 뒤 앱 상태를 확인하세요"
        const val REOPENED_FAILURE = "공개 승인으로 앱이 다시 운영되어 삭제하지 않았습니다"
    }
}
