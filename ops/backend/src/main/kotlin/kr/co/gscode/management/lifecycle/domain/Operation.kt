package kr.co.gscode.management.lifecycle.domain

import kr.co.gscode.management.app.domain.AppStatus
import java.time.OffsetDateTime

/**
 * 앱마다 한 번에 하나만 진행되는 비동기 작업(API 명세서 `Operation`).
 *
 * @property started 시작 기록 종류
 * @property succeeded 성공 기록 종류
 * @property failed 실패 기록 종류
 * @property startableFrom 이 작업을 시작할 수 있는 저장 상태(기능 명세서 0.1)
 *
 * 보관(`ARCHIVE`)은 정리 2단계(ADR 0033)에서 없앴다. 지난 기록을 읽으려고 남기고, 새로 시작할 수 없다.
 * 복구(`RESTORE`)는 지난 판의 보관 복구 대신 비활성 앱을 백업으로 되살린다(9.3.12).
 */
enum class Operation(
    val started: LifecycleEventType,
    val succeeded: LifecycleEventType,
    val failed: LifecycleEventType,
    val startableFrom: Set<AppStatus>,
) {
    STOP(
        LifecycleEventType.STOP_STARTED,
        LifecycleEventType.STOPPED,
        LifecycleEventType.STOP_FAILED,
        setOf(AppStatus.DEVELOPING, AppStatus.OPERATING),
    ),
    RESTART(
        LifecycleEventType.RESTART_STARTED,
        LifecycleEventType.RESTARTED,
        LifecycleEventType.RESTART_FAILED,
        setOf(AppStatus.STOPPED),
    ),
    ARCHIVE(
        LifecycleEventType.ARCHIVE_STARTED,
        LifecycleEventType.ARCHIVED,
        LifecycleEventType.ARCHIVE_FAILED,
        emptySet(),
    ),

    /** 비활성 앱을 백업으로 복구해 중단 상태로 돌린다. 복구할 수 있는지(백업 삭제일 전날까지)는 시작할 때 따로 확인한다. */
    RESTORE(
        LifecycleEventType.RESTORE_STARTED,
        LifecycleEventType.RESTORED,
        LifecycleEventType.RESTORE_FAILED,
        setOf(AppStatus.DISPOSED),
    ),

    /** 중지된 앱(2단계 전에 보관된 앱 포함)을 폐기한다. */
    DISPOSE(
        LifecycleEventType.DISPOSE_STARTED,
        LifecycleEventType.DISPOSED,
        LifecycleEventType.DISPOSE_FAILED,
        setOf(AppStatus.STOPPED, AppStatus.ARCHIVED, AppStatus.DISPOSED),
    ),
}

/** 작업 결과(API 명세서 `OperationStatus`). */
enum class OperationStatus {
    IN_PROGRESS,
    SUCCEEDED,
    FAILED,
}

/**
 * 진행 중인 작업 한 건. 시작 기록(`*_STARTED`)에서 읽는다.
 *
 * @property startedEventId 시작 기록 ID. 같은 앱의 작업이라도 이 값이 다르면 다른 작업이다
 * @property actorId 시작한 관리자. 자동이면 null이고, 결과 기록도 같은 값으로 남긴다
 * @property reason 시작 기록의 사유
 */
data class RunningOperation(
    val appId: Long,
    val operation: Operation,
    val startedEventId: Long,
    val actorId: Long?,
    val reason: String?,
    val startedAt: OffsetDateTime,
)
