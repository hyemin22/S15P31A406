package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * 비동기 작업 실행기(기능 명세서 0.7). 리더 인스턴스에서만 5초마다 진행 중 작업을 가져가, 그 작업의 [OperationProcedure]를 단계별로 진행한다.
 *
 * - 재시도(`StepResult.Retry`)한 작업은 대기 시간이 지난 뒤 그 단계부터 다시 실행한다. 진행 위치는 메모리에만 두므로,
 *   리더가 바뀌면 새 리더가 처음 단계부터 다시 실행한다(정합화). 그래서 각 단계는 다시 실행해도 안전해야 한다.
 * - 단계에서 예상하지 못한 예외가 나면 작업을 열어 둔 채 기본 대기 시간 뒤 그 단계부터 다시 실행한다. 어디까지 바뀌었는지 모르는 채 실패로 닫지 않는다.
 * - 절차가 없는 작업은 건드리지 않는다.
 */
@Component
class OperationExecutor(
    private val leaderElection: LeaderElection,
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val operationResultRecorder: OperationResultRecorder,
    procedures: List<OperationProcedure>,
    @Qualifier("applicationTaskExecutor") private val taskExecutor: Executor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val procedures = procedures.associateBy { it.operation }

    /** 재시도를 기다리는 작업(시작 기록 ID → 다시 실행할 단계와 시각). */
    private val retries = ConcurrentHashMap<Long, Retry>()

    /** 지금 이 인스턴스에서 실행 중인 작업의 시작 기록 ID. */
    private val running = ConcurrentHashMap.newKeySet<Long>()

    /** 진행 중 작업을 가져가 실행한다. 리더가 아니면 재시도 대기 목록을 비우고 아무것도 하지 않는다. */
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    fun poll() {
        if (!leaderElection.isLeader()) {
            retries.clear()
            return
        }
        val operations = lifecycleStateRepository.findRunningOperations()
        retries.keys.retainAll(operations.map { it.startedEventId }.toSet())
        val now = clock.instant()
        for (operation in operations) {
            val procedure = procedures[operation.operation] ?: continue
            val retry = retries[operation.startedEventId]
            if (retry != null && retry.at.isAfter(now)) continue
            if (!running.add(operation.startedEventId)) continue
            taskExecutor.execute {
                try {
                    run(operation, procedure, retry?.step ?: 0)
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
        from: Int,
    ) {
        // 가져온 뒤 다른 실행이 끝냈을 수 있다. 끝난 작업의 단계를 다시 돌리지 않는다.
        if (lifecycleStateRepository.findRunningOperation(operation.appId)?.startedEventId != operation.startedEventId) return
        // 배포 플랫폼에서 삭제된 앱이면 단계를 실행하지 않고 실패로 닫는다.
        if (operationResultRecorder.closeIfDeleted(operation)) return
        val complete =
            OperationStep(COMPLETE) {
                operationResultRecorder.succeed(it, procedure)
                StepResult.Next
            }
        val steps = procedure.steps + complete
        for (index in from until steps.size) {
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
                    return
                }
                is StepResult.Fail -> {
                    operationResultRecorder.fail(operation, procedure, step.name, result.detail)
                    break
                }
            }
        }
        retries.remove(operation.startedEventId)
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

    private data class Retry(
        val step: Int,
        val at: Instant,
    )

    private companion object {
        /** 모든 단계가 끝난 뒤 성공 기록을 남기는 마지막 단계. 실패로 닫지 않으므로 `failed_step`에는 나오지 않는다. */
        const val COMPLETE = "COMPLETE"
    }
}
