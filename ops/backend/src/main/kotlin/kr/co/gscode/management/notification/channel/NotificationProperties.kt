package kr.co.gscode.management.notification.channel

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 알림 발송 설정입니다(`gscode.notification.*`).
 *
 * @property teams Teams 워크플로 webhook 설정. URL을 비우면 Teams 발송을 건너뜁니다.
 * @property outlook Outlook 메일 워크플로 webhook 설정. URL을 비우면 Outlook 발송을 건너뜁니다.
 * @property webBaseUrl 운영 관리 화면 주소. Teams 카드의 "열기" 버튼과 Outlook 메일의 링크가 알림 링크(`/services/12` 등) 앞에 붙입니다.
 * @property retry 외부 채널 실패 시 재시도. 기능 명세서 9.4.1은 1분 간격 3회입니다.
 */
@ConfigurationProperties("gscode.notification")
data class NotificationProperties(
    val teams: Teams = Teams(),
    val outlook: Outlook = Outlook(),
    val webBaseUrl: String = "",
    val retry: Retry = Retry(),
) {
    /** @property webhookUrl 워크플로 "웹훅 요청을 받으면 채널에 게시" 흐름의 HTTP POST URL. 서명이 들어 있는 비밀값입니다. */
    data class Teams(
        val webhookUrl: String = "",
    )

    /** @property webhookUrl 워크플로 "Teams 웹후크 요청이 수신된 경우" → "메일 보내기(V2)" 흐름의 HTTP POST URL. 서명이 들어 있는 비밀값입니다. */
    data class Outlook(
        val webhookUrl: String = "",
    )

    data class Retry(
        val maxRetries: Long = 3,
        val delay: Duration = Duration.ofMinutes(1),
    )

    /**
     * 알림 링크를 운영 관리 화면의 절대 주소로 바꿉니다.
     *
     * @param url 알림 링크. 화면 안의 경로(`/services/12`)거나 절대 주소
     * @return 절대 주소. 링크가 없거나, 경로인데 화면 주소가 비어 있으면 null
     */
    fun absoluteLink(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        val base = webBaseUrl.trimEnd('/')
        return if (base.isEmpty()) null else base + url
    }
}
