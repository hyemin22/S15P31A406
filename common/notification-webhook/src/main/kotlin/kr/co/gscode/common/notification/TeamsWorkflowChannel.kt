package kr.co.gscode.common.notification

/**
 * Teams 워크플로(Power Automate) webhook으로 운영 채널에 Adaptive Card를 게시합니다.
 * 예전 Incoming Webhook(Office 365 커넥터)은 2026년 5월에 종료되어, "웹훅 요청을 받으면 채널에 게시" 템플릿으로 만든 URL을 씁니다.
 */
class TeamsWorkflowChannel(
    private val properties: NotificationWebhookProperties,
) : ExternalNotificationChannel {
    override val name = NAME

    private val webhook = WorkflowWebhook(properties.teams.webhookUrl)

    override val enabled: Boolean
        get() = webhook.configured

    override fun send(message: ExternalMessage) = webhook.post(card(message))

    /**
     * 워크플로 webhook이 받는 메시지 형식입니다. 본문은 Adaptive Card 하나입니다.
     * 제목·내용·받는 사람 이름에는 사용자가 정한 값이 섞이므로 마크다운 링크로 해석되지 않게 [NotificationText.markdown]을 거칩니다.
     * 제목 색은 이스케이프 전 제목의 종류로 정합니다.
     */
    internal fun card(message: ExternalMessage): Map<String, Any?> {
        val body =
            buildList {
                add(mapOf("type" to "TextBlock", "text" to SENDER, "isSubtle" to true, "size" to "Small", "weight" to "Bolder"))
                add(
                    mapOf(
                        "type" to "TextBlock",
                        "text" to NotificationText.markdown(message.title),
                        "weight" to "Bolder",
                        "size" to "Medium",
                        "color" to COLOR.getValue(NotificationTone.of(message.title)),
                        "spacing" to "None",
                        "wrap" to true,
                    ),
                )
                add(mapOf("type" to "TextBlock", "text" to NotificationText.markdown(message.content), "wrap" to true))
                if (message.recipientNames.isNotEmpty()) {
                    val names = NotificationText.markdown(message.recipientNames.joinToString(", "))
                    add(
                        mapOf(
                            "type" to "TextBlock",
                            "text" to "받는 사람: $names",
                            "isSubtle" to true,
                            "size" to "Small",
                            "separator" to true,
                            "wrap" to true,
                        ),
                    )
                }
            }
        val link = properties.absoluteLink(message.url)
        val content =
            buildMap {
                put("\$schema", "http://adaptivecards.io/schemas/adaptive-card.json")
                put("type", "AdaptiveCard")
                put("version", CARD_VERSION)
                put("body", body)
                if (link != null) {
                    val label = message.linkLabel ?: properties.linkLabel
                    put("actions", listOf(mapOf("type" to "Action.OpenUrl", "title" to label, "url" to link)))
                }
            }
        return mapOf(
            "type" to "message",
            "attachments" to
                listOf(mapOf("contentType" to "application/vnd.microsoft.card.adaptive", "contentUrl" to null, "content" to content)),
        )
    }

    companion object {
        /** 채널 이름([NotificationSentEvent.channels]에 씁니다) */
        const val NAME = "TEAMS"

        private const val CARD_VERSION = "1.4"

        /** 제목 글자색(Adaptive Card `color`)입니다. */
        private val COLOR =
            mapOf(
                NotificationTone.ATTENTION to "Attention",
                NotificationTone.WARNING to "Warning",
                NotificationTone.GOOD to "Good",
                NotificationTone.DEFAULT to "Default",
            )
    }
}
