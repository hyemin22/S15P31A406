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

    /**
     * HTML 본문입니다. 메일 프로그램(Outlook 데스크톱 포함)이 그대로 그리도록 표 배치와 인라인 스타일만 쓰고, 외부 폰트·이미지는 넣지 않습니다.
     * 발신 표시 · 종류별 강조선 · 제목 · 내용 · 버튼과 버튼이 열리지 않을 때의 주소 · 자동 발송 안내 순서입니다.
     * 앱 이름 등이 태그로 해석되지 않게 모든 값을 이스케이프하고, 내용의 줄바꿈은 `<br>`로 바꿉니다.
     */
    internal fun body(message: ExternalMessage): String {
        val accent = ACCENT.getValue(NotificationTone.of(message.title))
        val content = escape(message.content).replace("\n", "<br>")
        val link = properties.absoluteLink(message.url)
        val action =
            if (link == null) {
                ""
            } else {
                val href = escape(link)
                "<tr><td style=\"padding:24px 32px 0\">" +
                    "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>" +
                    "<td bgcolor=\"$PRIMARY\" style=\"border-radius:6px\">" +
                    "<a href=\"$href\" style=\"display:inline-block;padding:10px 20px;font-size:14px;font-weight:bold;" +
                    "color:#ffffff;text-decoration:none;border-radius:6px\">${escape(message.linkLabel ?: properties.linkLabel)}</a>" +
                    "</td></tr></table>" +
                    "<p style=\"margin:12px 0 0;font-size:12px;line-height:18px;color:$TEXT_SECONDARY\">버튼이 열리지 않으면 이 주소로 들어가세요.<br>" +
                    "<a href=\"$href\" style=\"color:$PRIMARY_BOLD;word-break:break-all\">$href</a></p>" +
                    "</td></tr>"
            }
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"$PAGE\">" +
            "<tr><td align=\"center\" style=\"padding:24px 12px\">" +
            "<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"#ffffff\" " +
            "style=\"width:100%;max-width:600px;border:1px solid $BORDER;border-top:4px solid $accent;font-family:$FONT;color:$TEXT\">" +
            "<tr><td style=\"padding:20px 32px 0;font-size:13px;font-weight:bold;color:$PRIMARY_BOLD\">$SENDER</td></tr>" +
            "<tr><td style=\"padding:8px 32px 0;font-size:20px;line-height:28px;font-weight:bold\">${escape(message.title)}</td></tr>" +
            "<tr><td style=\"padding:16px 32px 0;font-size:15px;line-height:24px\">$content</td></tr>" +
            action +
            "<tr><td style=\"padding:24px 32px 20px\"><p style=\"margin:0;padding-top:16px;border-top:1px solid $BORDER;" +
            "font-size:12px;line-height:18px;color:$TEXT_SECONDARY\">${SENDER}에서 자동으로 보낸 알림입니다.</p></td></tr>" +
            "</table></td></tr></table>"
    }

    private fun escape(value: String) = HtmlUtils.htmlEscape(value)

    companion object {
        /** 채널 이름([NotificationSentEvent.channels]에 씁니다) */
        const val NAME = "OUTLOOK"

        // GSC X 색(deployment/frontend/src/components/x/DESIGN.md). 메일에는 CSS 변수를 쓸 수 없어 값으로 적습니다.
        private const val PRIMARY = "#12a3ab"
        private const val PRIMARY_BOLD = "#0d7278"
        private const val TEXT = "#000000"
        private const val TEXT_SECONDARY = "#6a6a6a"
        private const val BORDER = "#e8e8e8"
        private const val PAGE = "#f5f5f5"

        // 받는 PC에 Pretendard가 있으면 쓰고, 없으면 기본 한글 글꼴로 보입니다(외부 웹 폰트는 쓰지 않음).
        private const val FONT = "Pretendard,'Apple SD Gothic Neo','Malgun Gothic',sans-serif"
        private val ACCENT =
            mapOf(
                NotificationTone.ATTENTION to "#dd0404",
                NotificationTone.WARNING to "#eaaa08",
                NotificationTone.GOOD to "#0a8342",
                NotificationTone.DEFAULT to PRIMARY,
            )
    }
}
