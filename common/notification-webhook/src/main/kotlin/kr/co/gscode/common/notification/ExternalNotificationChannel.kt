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
 * @property linkLabel 링크 글자. null이면 설정의 [NotificationWebhookProperties.linkLabel]을 씁니다.
 *   운영 관리가 담당자에게 포털 링크를 보낼 때처럼 설정과 다른 화면을 가리킬 때 줍니다.
 */
data class ExternalMessage(
    val title: String,
    val content: String,
    val url: String?,
    val recipientNames: List<String>,
    val recipientEmails: List<String>,
    val linkLabel: String? = null,
)

/**
 * 메일 머리말·Teams 카드 첫 줄의 발신 표시입니다. 운영 관리 알림도 현업자가 받으므로 화면 이름(운영 관리, 포털)은 적지 않습니다.
 */
internal const val SENDER = "GSCode"

/**
 * 메일·카드의 강조색입니다. 제목의 종류(기능 명세서 9.4.1 `[종류] {앱}`, 공개 심사 결과 `「앱」 결과`)에 든 말로 정합니다.
 * 앱 이름에 든 말로 색이 바뀌지 않도록 종류 부분만 봅니다. 실패·장애가 먼저이므로 `[비활성 복구 실패]`는 [ATTENTION]입니다.
 * 관리자에게 온 요청(`「앱」 공개 요청`, 중단된 앱의 `「앱」 복구 요청`, S15P31A406-444)은 아직 끝난 일이 아니므로 [GOOD]이 아닌 [DEFAULT]입니다.
 */
internal enum class NotificationTone {
    ATTENTION,
    WARNING,
    GOOD,
    DEFAULT,
    ;

    companion object {
        fun of(title: String): NotificationTone {
            val kind =
                when {
                    title.startsWith("[") && "]" in title -> title.substring(1, title.indexOf(']'))
                    "」" in title -> title.substringAfterLast('」')
                    else -> title
                }
            return when {
                listOf("장애", "실패", "거부").any { it in kind } -> ATTENTION
                listOf("예고", "지연", "보완 요청").any { it in kind } -> WARNING
                "요청" in kind -> DEFAULT
                listOf("복구", "완료", "승인").any { it in kind } -> GOOD
                else -> DEFAULT
            }
        }
    }
}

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
