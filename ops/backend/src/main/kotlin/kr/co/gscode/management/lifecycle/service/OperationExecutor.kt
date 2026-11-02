package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.config.OperationTaskExecutorConfig
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * 비동기 작업 실행기(기능 명세서 0.7). 리더 인스턴스에서만 5초마다 진행 중 작업을 가져가, 그 작업의 [OperationProcedure]를 단계별로 진행한다.
 *
 * - 단계는 작업 전용 스레드 풀([OperationTaskExecutorConfig])에서 실행한다. 외부 알림 재시도가 스레드를 붙잡아도 작업이 밀리지 않게 하기 위해서다.
 * - 재시도(`StepResult.Retry`)한 작업은 대기 시간이 지난 뒤 그 단계부터 다시 실행한다. 진행 위치는 메모리에만 두므로,
 *   리더가 바뀌면 새 리더가 처음 단계부터 다시 실행한다(정합화). 그래서 각 단계는 다시 실행해도 안전해야 한다.
 * - 단계에서 예상하지 못한 예외가 나면 작업을 열어 둔 채 기본 대기 시간 뒤 그 단계부터 다시 실행한다. 어디까지 바뀌었는지 모르는 채 실패로 닫지 않는다.
 * - 실패 기록(`*_FAILED`와 실패 알림)을 남기다 예외가 나면, 단계를 다시 실행하지 않고 기본 대기 시간 뒤 기록만 다시 남긴다.
 *   되돌리기처럼 실패한 단계가 이미 한 일을 반복하지 않기 위해서다.
 * - 재시도는 상한이 없다. 시작한 지 30분이 지나도 재시도 중이면 관리자에게 `[작업 지연]`을 한 번 보낸다.
 * - 절차가 없는 작업은 건드리지 않는다. 단 정리 2단계(ADR 0033)로 없앤 작업(보관·보관 복구)이 남아 있으면 실패로 닫는다.
 *   그대로 두면 진행 중 작업으로 남아 그 앱의 중지·재시작·연장·폐기가 모두 막히기 때문이다.
 */
@Component
class OperationExecutor(
    private val leaderElection: LeaderElection,
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val operationResultRecorder: OperationResultRecorder,
    procedures: List<OperationProcedure>,
    @Qualifier(OperationTaskExecutorConfig.OPERATION_TASK_EXECUTOR) private val taskExecutor: Executor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val procedures = procedures.associateBy { it.operation }

    /** 재시도를 기다리는 작업(시작 기록 ID → 다시 실행할 단계와 시각). */
    private val retries = ConcurrentHashMap<Long, Retry>()

    /** 지금 이 인스턴스에서 실행 중인 작업의 시작 기록 ID. */
    private val running = ConcurrentHashMap.newKeySet<Long>()

    /** 오래 재시도한다고 관리자에게 이미 알린 작업의 시작 기록 ID. 리더가 바뀌면 다시 한 번 알릴 수 있다. */
    private val delayAlerted = ConcurrentHashMap.newKeySet<Long>()

    /** 진행 중 작업을 가져가 실행한다. 리더가 아니면 재시도 대기 목록을 비우고 아무것도 하지 않는다. */
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    fun poll() {
        if (!leaderElection.isLeader()) {
            retries.clear()
            return
        }
        val operations = lifecycleStateRepository.findRunningOperations()
        val runningIds = operations.map { it.startedEventId }.toSet()
        retries.keys.retainAll(runningIds)
        delayAlerted.retainAll(runningIds)
        val now = clock.instant()
        for (operation in operations) {
            val procedure = procedures[operation.operation]
            if (procedure == null) {
                if (operation.operation.startableFrom.isEmpty()) closeRetired(operation)
                continue
            }
            val retry = retries[operation.startedEventId]
            if (retry != null && retry.at.isAfter(now)) continue
            if (!running.add(operation.startedEventId)) continue
            taskExecutor.execute {
                try {
                    run(operation, procedure, retry)
                } catch (e: Exception) {
                    log.error("작업을 진행하지 못했습니다. 다음 확인 때 다시 실행합니다. appId={}, operation={}", operation.appId, operation.operation, e)
                } finally {
                    running.remove(operation.startedEventId)
                }
            }
        }
    }

    private fun run(
        operation: RunningOperation,
        procedure: OperationProcedure,
        retry: Retry?,
    ) {
        // 가져온 뒤 다른 실행이 끝냈을 수 있다. 끝난 작업의 단계를 다시 돌리지 않는다.
        if (lifecycleStateRepository.findRunningOperation(operation.appId)?.startedEventId != operation.startedEventId) return
        // 배포 플랫폼에서 삭제된 앱이면 단계를 실행하지 않고 실패로 닫는다.
        if (operationResultRecorder.closeIfDeleted(operation)) return
        if (retry?.failure != null) {
            closeFailed(operation, procedure, retry.step, retry.failure)
            return
        }
        val complete =
            OperationStep(COMPLETE) {
                operationResultRecorder.succeed(it, procedure)
                StepResult.Next
            }
        val steps = procedure.steps + complete
        for (index in (retry?.step ?: 0) until steps.size) {
            if (!leaderElection.isLeader()) return
            val step = steps[index]
            when (val result = attempt(operation, step)) {
                StepResult.Next -> continue
                is StepResult.Retry -> {
                    log.warn(
                        "작업 단계를 나중에 다시 실행합니다. appId={}, operation={}, step={}, reason={}",
                        operation.appId,
                        operation.operation,
                        step.name,
                        result.reason,
                    )
                    retries[operation.startedEventId] = Retry(index, clock.instant().plus(result.after))
                    alertIfDelayed(operation, step.name, result.reason)
                    return
                }
                is StepResult.Fail -> {
                    closeFailed(operation, procedure, index, Failure(step.name, result.detail))
                    return
                }
            }
        }
        retries.remove(operation.startedEventId)
    }

    /** 없앤 작업을 닫는다. 실패하면 다음 확인 때 다시 시도한다. */
    private fun closeRetired(operation: RunningOperation) {
        try {
            operationResultRecorder.closeRetired(operation)
        } catch (e: Exception) {
            log.error("없앤 작업을 닫지 못했습니다. 다음 확인 때 다시 시도합니다. appId={}, operation={}", operation.appId, operation.operation, e)
        }
    }

    /** 실패 기록을 남긴다. 기록하다 예외가 나면 [index] 단계를 다시 실행하지 않고 기본 대기 시간 뒤 기록만 다시 시도한다. */
    private fun closeFailed(
        operation: RunningOperation,
        procedure: OperationProcedure,
        index: Int,
        failure: Failure,
    ) {
        try {
            operationResultRecorder.fail(operation, procedure, failure.step, failure.detail)
            retries.remove(operation.startedEventId)
        } catch (e: Exception) {
            log.error(
                "작업 실패를 기록하지 못했습니다. 기록만 나중에 다시 남깁니다. appId={}, operation={}, step={}",
                operation.appId,
                operation.operation,
                failure.step,
                e,
            )
            retries[operation.startedEventId] = Retry(index, clock.instant().plus(StepResult.DEFAULT_RETRY_DELAY), failure)
        }
    }

    /** 시작한 지 [DELAY_ALERT_AFTER]가 지나도 재시도 중이면 관리자에게 한 번 알린다. 알림이 실패해도 작업 진행에는 영향이 없다. */
    private fun alertIfDelayed(
        operation: RunningOperation,
        step: String,
        reason: String,
    ) {
        val elapsed = Duration.between(operation.startedAt.toInstant(), clock.instant())
        if (elapsed < DELAY_ALERT_AFTER || !delayAlerted.add(operation.startedEventId)) return
        try {
            operationResultRecorder.notifyDelayed(operation, step, reason)
        } catch (e: Exception) {
            delayAlerted.remove(operation.startedEventId)
            log.error("작업 지연 알림을 보내지 못했습니다. appId={}, operation={}", operation.appId, operation.operation, e)
        }
    }

    private fun attempt(
        operation: RunningOperation,
        step: OperationStep,
    ): StepResult =
        try {
            step.run(operation)
        } catch (e: Exception) {
            log.error("작업 단계에서 예외가 났습니다. appId={}, operation={}, step={}", operation.appId, operation.operation, step.name, e)
            StepResult.Retry("예외: ${e.message}")
        }

    /** 다시 실행할 단계와 시각. [failure]가 있으면 단계는 이미 실패로 끝났고 실패 기록만 다시 남긴다. */
    private data class Retry(
        val step: Int,
        val at: Instant,
        val failure: Failure? = null,
    )

    /** 남기지 못한 실패 기록(실패 단계와 원인). */
    private data class Failure(
        val step: String,
        val detail: String,
    )

    private companion object {
        /** 모든 단계가 끝난 뒤 성공 기록을 남기는 마지막 단계. 실패로 닫지 않으므로 `failed_step`에는 나오지 않는다. */
        const val COMPLETE = "COMPLETE"

        /** 이만큼 재시도해도 끝나지 않으면 관리자에게 알린다. */
        val DELAY_ALERT_AFTER: Duration = Duration.ofMinutes(30)
    }
}
