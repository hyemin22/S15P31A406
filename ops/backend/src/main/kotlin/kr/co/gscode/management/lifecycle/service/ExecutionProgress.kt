package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime

/**
 * 작업이 되돌리기 어려운 단계에 들어섰는지를 기록으로 남긴다. 리더가 바뀌면 절차를 처음 단계부터 다시 실행하므로,
 * 메모리가 아닌 기록으로 판단한다.
 * - 재시작: DB 복원 시간과 Pod 기동 유예를 분리한다. 실행 재개 시각은 리더가 바뀌어도 늘어나지 않는다.
 * - 중단: 실행 정지를 요청한 뒤로는 앞 단계(대상 재확인·심사 취소·사전 점검)를 다시 판정하지 않는다.
 */
@Service
class ExecutionProgress(
    private val jdbc: JdbcClient,
    private val states: LifecycleStateRepository,
    private val events: LifecycleEventRecorder,
    private val transactions: TransactionTemplate,
) {
    /** 같은 시작 이벤트의 최초 실행 재개 시각만 기록한다. */
    fun markStarted(operation: RunningOperation): OffsetDateTime = mark(operation, LifecycleEventType.EXECUTION_RESUMED)

    /** 현재 복구 작업의 실행 재개 시각이다. DB 복원 중이면 아직 없다. */
    fun findStarted(operation: RunningOperation): OffsetDateTime? = find(operation, LifecycleEventType.EXECUTION_RESUMED)

    /** 중단 작업이 실행 정지를 요청하기 직전에 한 번만 기록한다. */
    fun markStopped(operation: RunningOperation): OffsetDateTime = mark(operation, LifecycleEventType.EXECUTION_STOPPED)

    /** 현재 중단 작업이 실행 정지를 요청한 시각이다. 아직 요청 전이면 없다. */
    fun findStopped(operation: RunningOperation): OffsetDateTime? = find(operation, LifecycleEventType.EXECUTION_STOPPED)

    private fun mark(
        operation: RunningOperation,
        type: LifecycleEventType,
    ): OffsetDateTime =
        checkNotNull(
            transactions.execute {
                checkNotNull(states.lockApp(operation.appId))
                check(states.findRunningOperation(operation.appId)?.startedEventId == operation.startedEventId) { "이미 끝난 작업입니다" }
                find(operation, type) ?: checkNotNull(
                    events
                        .record(
                            operation.appId,
                            type,
                            operation.actorId,
                            detail = marker(operation),
                        ).createdAt,
                )
            },
        )

    private fun find(
        operation: RunningOperation,
        type: LifecycleEventType,
    ): OffsetDateTime? =
        jdbc
            .sql(
                "SELECT created_at FROM lifecycle_event WHERE app_id = :id AND event_type = CAST(:type AS lifecycle_event_type) " +
                    "AND detail = :marker AND lifecycle_event_id > :started ORDER BY lifecycle_event_id LIMIT 1",
            ).param("id", operation.appId)
            .param("type", type.name)
            .param("marker", marker(operation))
            .param("started", operation.startedEventId)
            .query(OffsetDateTime::class.java)
            .optional()
            .orElse(null)

    private fun marker(operation: RunningOperation) = "작업 #${operation.startedEventId}"
}
