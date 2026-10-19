package kr.co.gscode.deployment.global.error

import org.springframework.http.HttpStatus

/**
 * API 명세의 오류 코드 목록입니다(docs/wiki/02-architecture/api-spec.md#오류-코드).
 * 메시지는 명세의 이름과 같은 문구를 씁니다. 기능을 구현하면서 해당 분류의 코드를 추가합니다.
 */
enum class ErrorCode(
    val status: HttpStatus,
    val code: String,
    val message: String,
) {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "ERR-COMMON-01", "잘못된 요청입니다."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "ERR-COMMON-02", "로그인이 필요합니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "ERR-COMMON-03", "요청한 자원에 대한 접근 권한이 없습니다."),
    ENDPOINT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-COMMON-04", "Endpoint가 존재하지 않습니다."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "ERR-COMMON-05", "알 수 없는 오류가 발생했습니다."),
    NOT_IMPLEMENTED(HttpStatus.NOT_IMPLEMENTED, "ERR-COMMON-06", "해당 기능은 아직 구현되지 않았습니다."),
    EXTERNAL_SYSTEM_ERROR(HttpStatus.BAD_GATEWAY, "ERR-COMMON-07", "외부 시스템 연동에 실패했습니다."),
}
