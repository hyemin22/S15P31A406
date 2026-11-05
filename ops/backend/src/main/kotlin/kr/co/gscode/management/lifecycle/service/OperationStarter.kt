package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/**
 * 비동기 작업을 시작한다(기능 명세서 0.7). 시작 기록(`*_STARTED`)만 남기고 바로 돌아오며, 절차는 리더의 [OperationExecutor]가 진행한다.
 * 수동 중지·재시작·복구 API(202)와 00:30 배치(자동 중지·폐기)가 같이 쓴다.
 */
@Service
class OperationStarter(
    private val appOperationLock: AppOperationLock,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
    private val appRuntimeRepository: AppRuntimeRepository,
) {
    /**
     * 앱 행을 잠그고 전제 상태와 진행 중 작업을 확인한 뒤 시작 기록을 남긴다.
     *
     * @param appId 앱 ID
     * @param operation 시작할 작업
     * @param actorId 시작한 관리자. 자동이면 null
     * @param reason 사유
     * @param startable 저장 상태 밖의 전제 조건. 앱 행을 잠근 뒤 확인하고, false면 [StartResult.NotStartable]이다(예: 복구 기한)
     * @return 시작 결과. 거절할 때 쓸 오류 코드는 호출한 쪽이 정한다(없음 404, 그 밖은 409 `ERR-SVC-01`)
     */
    @Transactional
    fun start(
        appId: Long,
        operation: Operation,
        actorId: Long?,
        reason: String?,
        startable: () -> Boolean = { true },
    ): StartResult =
        when (val lock = appOperationLock.lock(appId)) {
            AppLockResult.NotFound -> StartResult.NotFound
            is AppLockResult.Busy -> StartResult.Busy(lock.operation)
            is AppLockResult.Acquired -> {
                if (lock.status !in operation.startableFrom || !startable()) {
                    StartResult.NotStartable(lock.status)
                } else if (appRuntimeRepository.findOpenReviewStatus(appId) == PROMOTING) {
                    // 공개 승인을 반영하는 중이면 시작하지 않는다(S15P31A406-526). 반영(배포 플랫폼)은 같은 앱 행을 잠근 뒤 앱을
                    // 운영 중으로 바꾸므로, 여기서 시작하면 단계가 실행될 때는 이미 운영 중인 앱을 지우거나 권한을 회수할 수 있다.
                    // 시작한 뒤에는 배포 플랫폼이 새 승인을 거절하므로 이 확인으로 엇갈림이 닫힌다.
                    StartResult.Promoting
                } else {
                    val event = lifecycleEventRecorder.record(appId, operation.started, actorId, detail = reason)
                    StartResult.Started(checkNotNull(event.id), checkNotNull(event.createdAt))
                }
            }
        }
}

/** [OperationStarter.start]의 결과. */
sealed interface StartResult {
    /** 시작 기록을 남겼다. 202 응답의 `eventId`·`startedAt`이다. */
    data class Started(
        val eventId: Long,
        val startedAt: OffsetDateTime,
    ) : StartResult

    /** 같은 앱에 [operation]이 진행 중이다. */
    data class Busy(
        val operation: Operation,
    ) : StartResult

    /** 저장 상태가 [status]라 이 작업을 시작할 수 없다. */
    data class NotStartable(
        val status: AppStatus,
    ) : StartResult

    /** 앱이 없다. */
    data object NotFound : StartResult

    /** 공개 승인한 요청을 반영하는 중(`PROMOTING`)이라 시작할 수 없다. 반영이 끝난 뒤 앱 상태를 보고 다시 판단한다. */
    data object Promoting : StartResult
}

private const val PROMOTING = "PROMOTING"
