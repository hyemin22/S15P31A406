package kr.co.gscode.management.global.response

import com.fasterxml.jackson.annotation.JsonInclude
import kr.co.gscode.management.global.exception.ErrorCode

/** 오류 응답의 공통 형식입니다. 상태 코드와 관계없이 `error` 객체 하나로 응답합니다. */
data class ErrorResponse(
    val error: ErrorBody,
) {
    /** `fields`는 요청 값 검증에 실패했을 때만, `traceId`는 서버 내부 오류일 때만 담습니다. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class ErrorBody(
        val code: String,
        val message: String,
        val fields: List<FieldError>? = null,
        val traceId: String? = null,
    )

    data class FieldError(
        val field: String,
        val reason: String,
    )

    companion object {
        fun of(
            errorCode: ErrorCode,
            fields: List<FieldError>? = null,
            traceId: String? = null,
        ) = ErrorResponse(ErrorBody(errorCode.code, errorCode.message, fields, traceId))
    }
}
