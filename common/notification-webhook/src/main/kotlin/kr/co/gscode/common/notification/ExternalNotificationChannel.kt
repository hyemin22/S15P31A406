package kr.co.gscode.common.notification

/** 플랫폼 알림 밖으로 알림을 보내는 채널입니다. Teams와 Outlook이 있습니다. */
interface ExternalNotificationChannel {
    /** 채널 이름입니다. 운영 관리 NOTI-04 응답의 `channel` 값으로도 씁니다. */
    val name: String

    /** 연동 설정이 있어서 보낼 수 있는지입니다. 꺼져 있으면 발송을 건너뜁니다. */
    val enabled: Boolean

    /** 한 번 보냅니다. 실패하면 예외를 던지고, 재시도는 호출한 쪽이 정합니다. */
    fun send(message: ExternalMessage)
}

/**
 * 외부 채널로 보낼 알림 한 건입니다. Teams는 채널 하나에 게시하므로 받는 사람 이름을 본문에 적고, Outlook은 받는 사람 모두에게 메일 한 통을 보냅니다.
 *
 * @property url 화면 안의 경로(예: 운영 관리 `/services/12`, 포털 `/apps/3`). 없으면 링크를 달지 않습니다.
 * @property recipientNames 받는 사람 이름(Teams 본문)
 * @property recipientEmails 받는 사람 메일 주소(`member.email`, Outlook 받는 사람)
 */
data class ExternalMessage(
    val title: String,
    val content: String,
    val url: String?,
    val recipientNames: List<String>,
    val recipientEmails: List<String>,
)

/**
 * 플랫폼 알림을 남겼다는 이벤트입니다. 알림을 남긴 트랜잭션이 커밋된 뒤 [ExternalNotificationDispatcher]가 외부 채널로 보냅니다.
 *
 * @property channels 보낼 채널 이름([ExternalNotificationChannel.name]). null이면 켜진 채널 모두에 보냅니다.
 *   받는 사람마다 링크가 달라 Outlook 메일만 따로 보낼 때 씁니다(운영 관리 담당자 알림).
 */
data class NotificationSentEvent(
    val message: ExternalMessage,
    val channels: Set<String>? = null,
)
