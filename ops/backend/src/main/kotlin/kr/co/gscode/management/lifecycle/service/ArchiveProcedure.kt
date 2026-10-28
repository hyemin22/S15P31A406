package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * 보관 절차(기능 명세서 9.3.8). 자동 보관(중지 30일 뒤, 수행자 없음)과 수동 보관(LC-03)이 같은 절차를 쓴다.
 *
 * 중지된 앱의 실행 자원(컨테이너 앱) 또는 정적 파일(정적 앱)만 지우고, 데이터·설정·이미지·백업은 폐기 전까지 남긴다.
 * 지운 자원은 되돌릴 수 없으므로 일부 환경만 지워지고 실패하면 그대로 실패로 닫고, 다시 보관하면 이어서 지운다(자원 제거는 멱등).
 * 알림은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보낸다.
 */
@Component
class ArchiveProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.ARCHIVE

    override val steps = listOf(OperationStep("DELETE_RESOURCES", ::deleteResources))

    override fun complete(operation: RunningOperation): Completion {
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.ARCHIVED)
        notifyArchived(operation)
        return Completion()
    }

    /** 실패 알림(9.3.8): 관리자에게 원인과 다시 보관하는 방법을 보낸다. 자동 보관은 다음 정리 배치에서 다시 시도한다. */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        val app = app(operation)
        val next =
            if (operation.actorId == null) {
                "다음 정리 배치(00:30)에서 다시 보관합니다."
            } else {
                "보관을 다시 요청하세요."
            }
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("보관 실패", app.name),
                "실패 단계: 자원 제거\n원인: $detail\n앱은 중지 상태로 남아 있습니다. 이미 자원을 지운 환경은 재시작할 수 없으니 $next",
                detailUrl(operation),
            ),
            NotificationRecipients(admins = true),
        )
    }

    /** 보관 알림: 자동·수동 모두 담당자와 관리자에게 폐기 예정일을 보낸다(9.3.8, 9.3.11). 퇴사한 담당자 몫은 관리자에게 간다. */
    private fun notifyArchived(operation: RunningOperation) {
        val app = app(operation)
        val actor = operation.actorId?.let { checkNotNull(entityManager.find(Member::class.java, it)) }
        val cause =
            if (actor == null) {
                "중지 후 30일이 지나 자동으로 보관했습니다."
            } else {
                "관리자가 보관했습니다.\n보관한 관리자: ${actor.name}\n사유: ${operation.reason ?: "-"}"
            }
        val disposeOn = LocalDate.now(clock).plusDays(DISPOSE_AFTER_DAYS)
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("보관", app.name),
                "$cause\n실행 자원을 비웠고, 데이터는 폐기 전까지 남습니다.\n폐기 예정일: $disposeOn\n다시 쓰려면 관리자에게 복구를 요청하세요.",
                detailUrl(operation),
            ),
            NotificationRecipients(owners = listOf(app.owner), admins = true),
        )
    }

    /** 두 환경의 자원 제거를 한 번에 요청한다. 배포가 없는 앱은 지울 것이 없어 그대로 통과한다. */
    private fun deleteResources(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        if (app.environments.isEmpty()) return StepResult.Next
        return log.callStep(operation, "배포 플랫폼에 자원 제거를 요청하지 못했습니다") { deploymentRuntimeClient.deleteResources(app.appId) }
    }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun detailUrl(operation: RunningOperation) = "/services/${operation.appId}"

    private companion object {
        /** 보관한 뒤 폐기까지의 날 수(기능 명세서 9.3.9, `A + 60`) */
        const val DISPOSE_AFTER_DAYS = 60L
    }
}
