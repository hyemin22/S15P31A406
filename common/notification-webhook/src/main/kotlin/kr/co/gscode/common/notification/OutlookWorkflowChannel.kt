package kr.co.gscode.common.notification

import org.springframework.web.util.HtmlUtils

/**
 * Outlook 메일을 Power Automate 워크플로 webhook으로 보냅니다. 흐름은 "Teams 웹후크 요청이 수신된 경우" 트리거에서
 * "메일 보내기(V2)"로 이어지고, 받는 사람·제목·본문 칸에 요청의 `to`·`subject`·`body`를 식(`triggerBody()?['to']` 등)으로 넣습니다.
 * 메일은 흐름의 Outlook 연결 계정이 보냅니다. 알림 한 건을 메일 한 통으로 보내고, 받는 사람은 모두 To에 넣습니다.
 */
class OutlookWorkflowChannel(
    private val properties: NotificationWebhookProperties,
) : ExternalNotificationChannel {
    override val name = NAME

    private val webhook = WorkflowWebhook(properties.outlook.webhookUrl)

    override val enabled: Boolean
        get() = webhook.configured

    override fun send(message: ExternalMessage) = webhook.post(mail(message))

    /** 흐름이 받는 요청 본문입니다. 받는 사람은 "메일 보내기(V2)"가 받는 형식대로 세미콜론으로 잇습니다. */
    internal fun mail(message: ExternalMessage): Map<String, String> =
        mapOf(
            "to" to message.recipientEmails.joinToString(";"),
            "subject" to message.title,
            "body" to body(message),
        )

    /** HTML 본문입니다. 앱 이름 등이 태그로 해석되지 않게 내용을 이스케이프하고, 줄바꿈은 `<br>`로 바꿉니다. */
    private fun body(message: ExternalMessage): String {
        val content = "<p>${HtmlUtils.htmlEscape(message.content).replace("\n", "<br>")}</p>"
        val link = properties.absoluteLink(message.url) ?: return content
        return "$content<p><a href=\"${HtmlUtils.htmlEscape(link)}\">${HtmlUtils.htmlEscape(properties.linkLabel)}</a></p>"
    }

    companion object {
        /** 채널 이름([NotificationSentEvent.channels]에 씁니다) */
        const val NAME = "OUTLOOK"
    }
}
