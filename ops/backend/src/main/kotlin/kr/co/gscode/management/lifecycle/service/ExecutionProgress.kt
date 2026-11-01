package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime

/** DB 복원 시간과 Pod 기동 유예를 분리한다. 실행 재개 시각은 리더가 바뀌어도 늘어나지 않는다. */
@Service
class ExecutionProgress(
    private val jdbc: JdbcClient,
    private val states: LifecycleStateRepository,
    private val events: LifecycleEventRecorder,
    private val transactions: TransactionTemplate,
) {
    /** 같은 시작 이벤트의 최초 실행 재개 시각만 기록한다. */
    fun markStarted(operation: RunningOperation): OffsetDateTime =
        checkNotNull(
            transactions.execute {
                checkNotNull(states.lockApp(operation.appId))
                check(states.findRunningOperation(operation.appId)?.startedEventId == operation.startedEventId) { "이미 끝난 복구 작업입니다" }
                findStarted(operation) ?: checkNotNull(
                    events
                        .record(
                            operation.appId,
                            LifecycleEventType.EXECUTION_RESUMED,
                            operation.actorId,
                            detail = marker(operation),
                        ).createdAt,
                )
            },
        )

    /** 현재 복구 작업의 실행 재개 시각이다. DB 복원 중이면 아직 없다. */
    fun findStarted(operation: RunningOperation): OffsetDateTime? =
        jdbc
            .sql(
                "SELECT created_at FROM lifecycle_event WHERE app_id = :id AND event_type = 'EXECUTION_RESUMED' " +
                    "AND detail = :marker AND lifecycle_event_id > :started ORDER BY lifecycle_event_id LIMIT 1",
            ).param("id", operation.appId)
            .param("marker", marker(operation))
            .param("started", operation.startedEventId)
            .query(OffsetDateTime::class.java)
            .optional()
            .orElse(null)

    private fun marker(operation: RunningOperation) = "작업 #${operation.startedEventId}"
}
