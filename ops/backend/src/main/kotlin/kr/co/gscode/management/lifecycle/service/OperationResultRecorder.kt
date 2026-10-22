package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 작업 결과(성공·`*_FAILED`)를 남긴다. 앱 행을 잠근 뒤 그 작업이 아직 진행 중일 때만 남기므로, 리더가 바뀌는 사이 두 인스턴스가 같은 작업을
 * 끝내려 해도 결과는 한 번만 남는다. 결과는 시작 기록과 같은 수행자로 남긴다.
 *
 * 배포 플랫폼의 프로젝트 삭제·이관(PROJ-09·10)은 앱을 바로 `DISPOSED`로 바꾼다. 그런 앱의 작업은 마무리하지 않고 실패로 닫아,
 * 삭제된 앱을 `STOPPED` 등으로 되살리지 않는다(폐기 작업 자신은 제외).
 */
@Service
class OperationResultRecorder(
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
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
     * 실패 기록을 남기고 절차의 실패 처리(알림 등)를 같은 트랜잭션에서 부른다. 앱 상태는 바꾸지 않는다.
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
        lockIfStillRunning(operation) ?: return false
        lifecycleEventRecorder.record(
            operation.appId,
            operation.operation.failed,
            operation.actorId,
            detail = detail,
            failedStep = failedStep,
        )
        procedure.failed(operation, failedStep, detail)
        return true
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
    ) = status == AppStatus.DISPOSED && operation.operation != Operation.DISPOSE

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
    }
}
