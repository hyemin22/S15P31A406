package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 작업 결과(성공·`*_FAILED`)를 남긴다. 앱 행을 잠근 뒤 그 작업이 아직 진행 중일 때만 남기므로, 리더가 바뀌는 사이 두 인스턴스가 같은 작업을
 * 끝내려 해도 결과는 한 번만 남는다. 결과는 시작 기록과 같은 수행자로 남긴다.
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
     * @return 기록했으면 true, 이미 끝난 작업이면 false
     */
    @Transactional
    fun succeed(
        operation: RunningOperation,
        procedure: OperationProcedure,
    ): Boolean {
        if (!lockIfStillRunning(operation)) return false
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
        if (!lockIfStillRunning(operation)) return false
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

    private fun lockIfStillRunning(operation: RunningOperation): Boolean {
        lifecycleStateRepository.lockApp(operation.appId)
        return lifecycleStateRepository.findRunningOperation(operation.appId)?.startedEventId == operation.startedEventId
    }
}
