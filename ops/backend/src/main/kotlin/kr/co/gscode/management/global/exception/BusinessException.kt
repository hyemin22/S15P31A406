package kr.co.gscode.management.global.exception

import kr.co.gscode.management.global.response.ErrorResponse

/**
 * 오류 코드로 응답할 예외입니다. [GlobalExceptionHandler]가 코드의 상태와 메시지로 응답합니다.
 * 서비스에서 요청 값을 검증했을 때는 [fields]에 문제가 된 필드를 담습니다.
 */
open class BusinessException(
    val errorCode: ErrorCode,
    val fields: List<ErrorResponse.FieldError>? = null,
) : RuntimeException(errorCode.message)
