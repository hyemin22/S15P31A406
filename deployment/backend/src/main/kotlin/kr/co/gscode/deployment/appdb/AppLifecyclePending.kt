package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse

/**
 * 중단·최종 삭제 내부 계약(INT-09~12)에서 앞 단계가 아직 반영되지 않아 운영 관리가 다시 시도하면 되는 상태다(409 ERR-SVC-05).
 * 기다리는 이유는 응답 `fields`의 `state`에 담는다. 외부 조회 실패·설정 오류 같은 진짜 실패는 이 예외를 쓰지 않는다.
 */
class AppLifecyclePendingException(
    val reason: String,
) : BusinessException(ErrorCode.APP_LIFECYCLE_PENDING, listOf(ErrorResponse.FieldError("state", reason)))

/** [value]가 거짓이면 [reason]을 기다리는 상태로 알린다. 다시 시도해도 같은 실패는 `check`를 그대로 쓴다. */
internal inline fun checkPending(
    value: Boolean,
    reason: () -> String,
) {
    if (!value) throw AppLifecyclePendingException(reason())
}
