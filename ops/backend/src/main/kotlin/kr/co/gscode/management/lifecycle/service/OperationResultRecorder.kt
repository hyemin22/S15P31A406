package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 작업 결과(성공·`*_FAILED`)를 남긴다. 앱 행을 잠근 뒤 그 작업이 아직 진행 중일 때만 남기므로, 리더가 바뀌는 사이 두 인스턴스가 같은 작업을
 * 끝내려 해도 결과는 한 번만 남는다. 결과는 시작 기록과 같은 수행자로 남긴다.
 *
 * 배포 플랫폼의 프로젝트 삭제·이관(PROJ-09·10)은 앱을 바로 `DISPOSED`로 바꾼다. 그런 앱의 작업은 마무리하지 않고 실패로 닫아,
 * 삭제된 앱을 `STOPPED` 등으로 되살리지 않는다(비활성화 작업 자신과, 비활성 앱을 되살리는 복구는 제외).
 */
@Service
class OperationResultRecorder(
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
) {
    /**
     * 절차를 마무리하고 성공 기록을 남긴다.
     *
     * @param operation 진행 중인 작업
     * @param procedure 그 작업의 절차
     * @return 기록했으면 true, 이미 끝난 작업이면 false. 앱이 삭제됐으면 실패로 닫고 false
     */
    @Transactional
    fun succeed(
        operation: RunningOperation,
        procedure: OperationProcedure,
    ): Boolean {
        val status = lockIfStillRunning(operation) ?: return false
        if (isDeleted(operation, status)) {
            recordDeleted(operation)
            return false
        }
        val completion = procedure.complete(operation)
        lifecycleEventRecorder.record(
            operation.appId,
            operation.operation.succeeded,
            operation.actorId,
            detail = completion.detail,
            backupKey = completion.backupKey,
        )
        if (completion.purged) lifecycleEventRecorder.record(operation.appId, LifecycleEventType.PURGED, operation.actorId)
        return true
    }

    /**
     * 앱이 삭제됐으면 작업을 실패로 닫는다. 실행기가 단계를 실행하기 전에 불러, 삭제된 앱에 배포 플랫폼 호출 등을 하지 않게 한다.
     *
     * @param operation 진행 중인 작업
     * @return 삭제된 앱이라 닫았으면 true
     */
    @Transactional
    fun closeIfDeleted(operation: RunningOperation): Boolean {
        val status = lockIfStillRunning(operation) ?: return false
        if (!isDeleted(operation, status)) return false
        recordDeleted(operation)
        return true
    }

    /**
     * 정리 2단계(ADR 0033)로 절차를 없앤 작업(보관·보관 복구)을 실패로 닫는다. 단계를 실행하지 않았으므로 앱 상태는 그대로이고,
     * 실패 단계와 알림은 없다. 닫힌 앱은 지금 상태대로 다음 정리를 받는다(중지된 앱은 폐기 대상).
     *
     * @param operation 진행 중인 작업
     * @return 닫았으면 true, 이미 끝난 작업이면 false
     */
    @Transactional
    fun closeRetired(operation: RunningOperation): Boolean {
        lockIfStillRunning(operation) ?: return false
        lifecycleEventRecorder.record(operation.appId, operation.operation.failed, operation.actorId, detail = RETIRED_DETAIL)
        return true
    }

    /**
     * 실패 기록을 남기고 절차의 실패 처리(알림 등)를 같은 트랜잭션에서 부른다. 앱 상태는 바꾸지 않는다.
     * 단계를 실행하는 동안 앱이 삭제됐으면 실패 단계와 알림 없이 삭제로 닫는다([closeIfDeleted]와 같음).
     *
     * @param operation 진행 중인 작업
     * @param procedure 그 작업의 절차
     * @param failedStep 실패한 단계 이름
     * @param detail 원인
     * @return 기록했으면 true, 이미 끝난 작업이면 false
     */
    @Transactional
    fun fail(
        operation: RunningOperation,
        procedure: OperationProcedure,
        failedStep: String,
        detail: String,
    ): Boolean {
        val status = lockIfStillRunning(operation) ?: return false
        if (isDeleted(operation, status)) {
            recordDeleted(operation)
            return true
        }
        lifecycleEventRecorder.record(
            operation.appId,
            operation.operation.failed,
            operation.actorId,
            detail = detail,
            failedStep = failedStep,
            backupKey = procedure.failureBackupKey(operation),
        )
        procedure.failed(operation, failedStep, detail)
        return true
    }

    /**
     * 작업이 오래 재시도만 하고 있다고 관리자에게 알린다(기능 명세서 0.7). 재시도로 끝나는 단계는 상한이 없으므로, 사람이 원인을 보게 한다.
     * 이미 끝난 작업이면 보내지 않는다.
     *
     * @param operation 진행 중인 작업
     * @param step 다시 시도하는 단계
     * @param reason 마지막 재시도 이유
     */
    @Transactional
    fun notifyDelayed(
        operation: RunningOperation,
        step: String,
        reason: String,
    ) {
        if (lifecycleStateRepository.findRunningOperation(operation.appId)?.startedEventId != operation.startedEventId) return
        val app = checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("작업 지연", app.name),
                "${OPERATION_LABEL[operation.operation]} 작업이 $step 단계를 계속 다시 시도하고 있습니다.\n마지막 원인: $reason\n" +
                    "끝날 때까지 이 앱의 다른 작업·연장·담당 변경은 거절됩니다. 배포 플랫폼 상태와 서버 로그를 확인하세요.",
                "/services/${operation.appId}",
            ),
            NotificationRecipients(admins = true),
        )
    }

    /** 앱 행을 잠그고, 그 작업이 아직 진행 중이면 앱 상태를 돌려준다. 이미 끝났으면 null. */
    private fun lockIfStillRunning(operation: RunningOperation): AppStatus? {
        val status = lifecycleStateRepository.lockApp(operation.appId) ?: return null
        val running = lifecycleStateRepository.findRunningOperation(operation.appId)
        return status.takeIf { running?.startedEventId == operation.startedEventId }
    }

    private fun isDeleted(
        operation: RunningOperation,
        status: AppStatus,
    ) = status == AppStatus.DISPOSED && operation.operation !in DISPOSED_OPERATIONS

    /** 실패 단계는 없음(절차의 단계가 아니라 다른 모듈이 앱을 지운 것). 실패 알림도 보내지 않는다(사용자가 직접 삭제함). */
    private fun recordDeleted(operation: RunningOperation) {
        lifecycleEventRecorder.record(
            operation.appId,
            operation.operation.failed,
            operation.actorId,
            detail = DELETED_DETAIL,
        )
    }

    private companion object {
        const val DELETED_DETAIL = "앱이 배포 플랫폼에서 삭제되어 작업을 마치지 않았습니다"
        const val RETIRED_DETAIL = "정리 2단계에서 없앤 작업이라 마치지 않았습니다. 앱 상태는 그대로입니다"

        /** 비활성(`DISPOSED`) 상태에서 진행하는 작업. 이 작업 중의 `DISPOSED`는 다른 모듈이 앱을 지운 것이 아니다. */
        val DISPOSED_OPERATIONS = setOf(Operation.DISPOSE, Operation.RESTORE)

        val OPERATION_LABEL =
            mapOf(
                Operation.STOP to "중단",
                Operation.RESTART to "재시작",
                Operation.ARCHIVE to "보관",
                Operation.RESTORE to "복구",
                Operation.DISPOSE to "비활성화",
            )
    }
}
