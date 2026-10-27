package kr.co.gscode.management.notification.dto

import kr.co.gscode.management.notification.channel.ChannelResult
import kr.co.gscode.management.notification.domain.Notification
import java.time.OffsetDateTime

/** NOTI-01 목록의 알림 한 건입니다. 읽지 않았으면 `checkedAt`이 `null`입니다. */
data class NotificationItem(
    val notificationId: Long,
    val title: String,
    val content: String,
    val url: String?,
    val createdAt: OffsetDateTime?,
    val checkedAt: OffsetDateTime?,
) {
    companion object {
        fun from(notification: Notification) =
            NotificationItem(
                notificationId = requireNotNull(notification.id),
                title = notification.title,
                content = notification.content,
                url = notification.url,
                createdAt = notification.createdAt,
                checkedAt = notification.checkedAt,
            )
    }
}

/** NOTI-01 응답입니다. 페이징 목록 형식에 헤더 배지용 `unreadCount`를 더합니다. */
data class NotificationPageResponse(
    val data: List<NotificationItem>,
    val page: Int,
    val totalCount: Long,
    val unreadCount: Long,
)

/** NOTI-04 응답입니다. 받는 사람과, 플랫폼 알림·외부 채널마다 결과를 담습니다. */
data class TestNotificationResponse(
    val notificationId: Long?,
    val recipient: TestRecipient,
    val channels: List<ChannelResult>,
)

/** 테스트 알림을 받은 회원입니다. 받는 사람을 고르지 않았으면 요청한 관리자 본인입니다. */
data class TestRecipient(
    val memberId: Long,
    val name: String,
)
