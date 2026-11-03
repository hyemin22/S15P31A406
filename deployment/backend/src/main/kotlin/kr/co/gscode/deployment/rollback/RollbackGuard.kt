package kr.co.gscode.deployment.rollback

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.stereotype.Component

/**
 * 롤백(DEP-13)이 진행 중인 앱에는 배포 정의를 바꾸는 다른 요청을 받지 않습니다(ERR-DEP-17).
 * 롤백은 공개 주소를 바꾸기 전까지 주소가 가리키지 않는 새 release를 두는데, 다른 커밋(확인용 배포·환경 변수·운영 관리 실행 정지 등)은
 * 주소가 가리키지 않는 release를 지우거나 지금 공개 release를 바꾸기 때문입니다. 호출하는 쪽이 앱 행을 잠근 트랜잭션 안에서 부릅니다.
 * 롤백도 앱 행을 잠그고 시작하므로 둘 중 하나만 먼저 반영됩니다.
 */
@Component
class RollbackGuard(
    private val rollbackRepository: AppRollbackRepository,
) {
    fun isRollingBack(appId: Long): Boolean = rollbackRepository.existsInProgress(appId)

    /** @throws BusinessException 롤백이 진행 중이면 409 ERR-DEP-17 */
    fun requireNotRollingBack(appId: Long) {
        if (isRollingBack(appId)) throw BusinessException(ErrorCode.ROLLBACK_IN_PROGRESS)
    }
}
