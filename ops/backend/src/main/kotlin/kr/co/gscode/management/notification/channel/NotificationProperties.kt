package kr.co.gscode.management.notification.channel

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 알림 발송 설정입니다(`gscode.notification.*`).
 *
 * @property teams Teams 워크플로 webhook 설정. URL을 비우면 Teams 발송을 건너뜁니다.
 * @property webBaseUrl 운영 관리 화면 주소. Teams 카드의 "열기" 버튼이 알림 링크(`/services/12` 등) 앞에 붙입니다.
 * @property retry 외부 채널 실패 시 재시도. 기능 명세서 9.4.1은 1분 간격 3회입니다.
 */
@ConfigurationProperties("gscode.notification")
data class NotificationProperties(
    val teams: Teams = Teams(),
    val webBaseUrl: String = "",
    val retry: Retry = Retry(),
) {
    /** @property webhookUrl 워크플로 "웹훅 요청을 받으면 채널에 게시" 흐름의 HTTP POST URL. 서명이 들어 있는 비밀값입니다. */
    data class Teams(
        val webhookUrl: String = "",
    )

    data class Retry(
        val maxRetries: Long = 3,
        val delay: Duration = Duration.ofMinutes(1),
    )
}
