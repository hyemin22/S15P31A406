package kr.co.gscode.management.notification.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/** 관리자 알림(NOTI-05)을 받을 범위입니다. */
enum class NotificationTarget {
    /** 퇴사자를 뺀 모든 회원 */
    ALL,

    /** [SendNotificationRequest.memberIds]로 고른 회원 */
    MEMBERS,
}

/** 관리자 알림 발송(NOTI-05) 요청입니다. 제목·링크 길이는 `notification` 테이블과 같습니다. */
data class SendNotificationRequest(
    @field:NotNull
    val target: NotificationTarget?,
    /** `MEMBERS`일 때 받는 회원 ID. 겹치면 한 번만 보냅니다. `ALL`이면 보지 않습니다. */
    @field:Size(max = MAX_MEMBERS, message = "한 번에 최대 {max}명까지 고를 수 있습니다.")
    val memberIds: List<Long>? = null,
    @field:NotEmpty(message = "채널을 하나 이상 고르세요.")
    val channels: Set<NotificationChannel>?,
    @field:NotBlank
    @field:Size(max = 200)
    val title: String?,
    @field:NotBlank
    @field:Size(max = 2000)
    val content: String?,
    /** 알림을 눌렀을 때 열 주소. 배포 포털 화면 안의 경로(`/apps/12`)거나 `https://` 주소입니다. */
    @field:Size(max = 255)
    @field:Pattern(regexp = "^(https://|/(?!/)).*", message = "https:// 주소나 /로 시작하는 포털 화면 경로를 입력하세요.")
    val url: String? = null,
) {
    companion object {
        const val MAX_MEMBERS = 100
    }
}

/** NOTI-05 응답입니다. 실제로 받는 회원 수와 채널별 결과를 담습니다. */
data class SendNotificationResponse(
    val recipientCount: Int,
    val channels: List<SendChannelResult>,
)

/**
 * NOTI-05 채널 하나의 결과입니다. `channel`·`status`·`detail`은 NOTI-04 응답과 같은 이름입니다.
 *
 * @property sentCount 플랫폼 알림은 남긴 수, Teams·Outlook은 발송을 맡긴 수(Teams는 운영 채널 게시 1건, Outlook은 메일 주소가 있는 받는 사람 수)
 * @property failedCount 보내지 못한 수. 메일 주소가 없는 회원(Outlook)입니다.
 * @property detail 사람이 읽는 설명. 예: `메일 주소가 없는 회원 2명`
 */
data class SendChannelResult(
    val channel: NotificationChannel,
    val status: SendStatus,
    val sentCount: Int,
    val failedCount: Int,
    val detail: String?,
)

/** NOTI-05 채널 결과입니다. */
enum class SendStatus {
    /** 플랫폼 알림을 남김 */
    SENT,

    /** 커밋 뒤 외부 채널로 보내도록 맡김. 실패하면 1분 간격 3회 재시도하고, 끝내 실패하면 서버 로그에만 남습니다(기능 명세서 9.4.1). */
    QUEUED,

    /** 보낼 수 있는 받는 사람이 없음(Outlook: 모두 메일 주소가 없음) */
    FAILED,

    /** webhook URL이 설정되지 않아 보내지 않음 */
    DISABLED,
}
