package kr.co.gscode.deployment.global.error

/** 오류 코드로 응답할 예외입니다. [GlobalExceptionHandler]가 코드의 상태와 메시지로 응답합니다. */
open class BusinessException(
    val errorCode: ErrorCode,
) : RuntimeException(errorCode.message)
