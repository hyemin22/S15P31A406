package kr.co.gscode.management.lifecycle.dto

import kr.co.gscode.management.app.domain.AppStatus
import java.time.LocalDate
import java.time.OffsetDateTime

/** 사용 기간 연장(LC-02)의 응답입니다. */
data class ExtendResponse(
    val projectId: Long,
    /** 새 사용 기한(지금 + 90일) */
    val expiresAt: OffsetDateTime,
)

/** 연장 화면 조회(LC-05)의 응답입니다. 알림 링크로 연 화면이 버튼과 안내 문구를 고르는 데 씁니다. */
data class ExtensionResponse(
    val projectId: Long,
    val name: String,
    val status: AppStatus,
    val lastAccessedAt: OffsetDateTime?,
    /** 응답 기한. 비활성이고 유효한 알림이 있을 때만 */
    val respondUntil: LocalDate?,
    val expiresAt: OffsetDateTime?,
    val extendable: Boolean,
    /** 연장할 수 없는 이유. 연장할 수 있으면 null */
    val blockedReason: ExtensionBlockedReason?,
    /** 관리자 연락 방법(서버 설정값) */
    val adminContact: String,
)

/** 연장할 수 없는 이유(API 명세서 LC-05 `blockedReason`). */
enum class ExtensionBlockedReason {
    /** 아직 비활성이 아님. 담당자가 요청했을 때만 */
    NOT_INACTIVE,

    /** 중지가 진행 중 */
    STOPPING,

    /** 중지됨(폐기, 지난 보관 포함). 관리자에게 재시작을 요청해야 함 */
    STOPPED,

    /** 중지 외의 작업이 진행 중 */
    OTHER_OPERATION,
}
