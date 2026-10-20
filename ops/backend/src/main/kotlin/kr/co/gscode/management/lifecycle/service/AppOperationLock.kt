package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * 앱 행 잠금(기능 명세서 0.7). 작업 시작(`*_STARTED` 기록), 연장, 담당 변경, 상태 변경은 모두 이 잠금을 얻은 트랜잭션 안에서
 * 전제 상태를 확인한 뒤 수행한다. 같은 앱에 동시에 들어온 요청은 차례로 진행되고, 뒤에 온 요청은 앞 요청이 남긴 상태·진행 중 작업을 보고 판단한다.
 *
 * 앱 엔티티는 잠근 뒤에 읽는다. 잠그기 전에 읽어 둔 엔티티는 영속성 컨텍스트에 남아 잠근 뒤에도 옛 값을 보여 준다.
 */
@Service
class AppOperationLock(
    private val lifecycleStateRepository: LifecycleStateRepository,
) {
    /**
     * 앱 행을 잠그고 진행 중인 작업이 있는지 확인한다. 호출한 쪽의 트랜잭션 안에서만 쓸 수 있다.
     *
     * @param appId 잠글 앱 ID
     * @return 잠금 결과. 거절할 때 쓸 오류 코드는 호출한 쪽이 정한다(없음 404, 진행 중 409)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lock(appId: Long): AppLockResult {
        val status = lifecycleStateRepository.lockApp(appId) ?: return AppLockResult.NotFound
        val operation = lifecycleStateRepository.findCurrentOperation(appId)
        return if (operation == null) AppLockResult.Acquired(status) else AppLockResult.Busy(status, operation)
    }
}

/** [AppOperationLock.lock]의 결과. */
sealed interface AppLockResult {
    /** 잠금을 얻었고 진행 중인 작업이 없다. 전제 상태는 [status]로 확인한다. */
    data class Acquired(
        val status: AppStatus,
    ) : AppLockResult

    /** 잠금은 얻었지만 [operation]이 진행 중이다(409 `ERR-SVC-01`). */
    data class Busy(
        val status: AppStatus,
        val operation: Operation,
    ) : AppLockResult

    /** 앱이 없다(404 `ERR-PROJ-01`). */
    data object NotFound : AppLockResult
}
