package kr.co.gscode.management.notification.channel

import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/**
 * Teams 워크플로(Power Automate) webhook으로 운영 채널에 Adaptive Card를 게시합니다.
 * 예전 Incoming Webhook(Office 365 커넥터)은 2026년 5월에 종료되어, "웹훅 요청을 받으면 채널에 게시" 템플릿으로 만든 URL을 씁니다.
 */
@Component
class TeamsWorkflowChannel(
    private val properties: NotificationProperties,
) : ExternalNotificationChannel {
    override val name = "TEAMS"

    override val enabled: Boolean
        get() = webhookUrl.isNotEmpty()

    private val webhookUrl = properties.teams.webhookUrl.trim()

    private val restClient =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply {
                    setReadTimeout(READ_TIMEOUT)
                },
            ).build()

    override fun send(message: ExternalMessage) {
        check(enabled) { "Teams webhook URL이 설정되지 않았습니다." }
        restClient
            .post()
            // URL의 서명(`sig`)과 인코딩된 경로(`%2F`)를 그대로 보내야 하므로 템플릿으로 다시 인코딩하지 않습니다.
            .uri(URI.create(webhookUrl))
            .contentType(MediaType.APPLICATION_JSON)
            .body(card(message))
            .retrieve()
            .toBodilessEntity()
    }

    /** 워크플로 webhook이 받는 메시지 형식입니다. 본문은 Adaptive Card 하나입니다. */
    internal fun card(message: ExternalMessage): Map<String, Any?> {
        val body =
            buildList {
                add(mapOf("type" to "TextBlock", "text" to message.title, "weight" to "Bolder", "size" to "Medium", "wrap" to true))
                add(mapOf("type" to "TextBlock", "text" to message.content, "wrap" to true))
                if (message.recipientNames.isNotEmpty()) {
                    val names = message.recipientNames.joinToString(", ")
                    add(mapOf("type" to "TextBlock", "text" to "받는 사람: $names", "isSubtle" to true, "size" to "Small", "wrap" to true))
                }
            }
        val link = linkOf(message.url)
        val content =
            buildMap {
                put("\$schema", "http://adaptivecards.io/schemas/adaptive-card.json")
                put("type", "AdaptiveCard")
                put("version", CARD_VERSION)
                put("body", body)
                if (link != null) put("actions", listOf(mapOf("type" to "Action.OpenUrl", "title" to "운영 관리에서 열기", "url" to link)))
            }
        return mapOf(
            "type" to "message",
            "attachments" to
                listOf(mapOf("contentType" to "application/vnd.microsoft.card.adaptive", "contentUrl" to null, "content" to content)),
        )
    }

    private fun linkOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        val base = properties.webBaseUrl.trimEnd('/')
        return if (base.isEmpty()) null else base + url
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val CARD_VERSION = "1.4"
    }
}
