package kr.co.gscode.management.global.exception

import org.springframework.http.HttpStatus

/**
 * 운영 관리가 쓰는 오류 코드입니다. 기준은 운영 관리 API 명세서의 "오류 코드"와 팀 API 명세의 같은 코드입니다.
 * 메시지는 팀 명세의 이름과 같은 문구를 씁니다. 기능을 구현하면서 필요한 코드만 추가합니다.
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
    EXTERNAL_SYSTEM_FAILED(HttpStatus.BAD_GATEWAY, "ERR-COMMON-07", "외부 시스템 연동에 실패했습니다."),

    NOTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-NOTI-01", "요청한 알림을 찾을 수 없습니다."),

    PROJECT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PROJ-01", "요청한 프로젝트를 찾을 수 없습니다."),
    INVALID_SERVICE_STATE(HttpStatus.CONFLICT, "ERR-SVC-01", "현재 상태에서 수행할 수 없는 작업입니다."),
    NOT_EXTENDABLE(HttpStatus.CONFLICT, "ERR-SVC-02", "연장 대상이 아닌 서비스입니다."),
    RESTART_BLOCKED(HttpStatus.CONFLICT, "ERR-SVC-03", "재시작 전 점검에서 띄울 수 없는 환경이 있어 재시작하지 않았습니다."),
    DEV_RELEASE_NOT_REVERTED(HttpStatus.CONFLICT, "ERR-SVC-04", "실패한 release를 정리하지 않았습니다."),

    RULE_VERSION_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-RULE-02", "요청한 규칙 묶음 버전을 찾을 수 없습니다."),
    RULE_BASE_CHANGED(HttpStatus.CONFLICT, "ERR-RULE-04", "그사이 현재 규칙 묶음이 바뀌었습니다."),
    RULE_VERSION_IN_USE(HttpStatus.CONFLICT, "ERR-RULE-05", "현재 적용 중인 규칙 묶음은 지울 수 없습니다."),

    LOG_STORE_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "ERR-LOG-03", "로그 저장소가 준비되지 않아 앱 로그를 조회할 수 없습니다."),
}
