package kr.co.gscode.common.notification

import org.springframework.web.util.HtmlUtils

/**
 * 외부 채널에 넣는 글자를 채널 형식에 맞게 이스케이프합니다.
 * 알림의 제목·내용·받는 사람 이름에는 사용자가 정한 값(앱 이름, 공개 요청 변경 내용 등)이 섞이므로,
 * 채널은 값을 넣기 전에 반드시 여기를 거칩니다. 링크는 [NotificationWebhookProperties.absoluteLink]로 만든 버튼만 씁니다.
 */
internal object NotificationText {
    /**
     * Teams Adaptive Card `TextBlock`의 마크다운에서 링크(`[글](주소)`)가 만들어지지 않게 대괄호를 백슬래시로 이스케이프합니다.
     * 다른 마크다운 문자까지 이스케이프하면 Teams 모바일 앱이 백슬래시를 그대로 보여 주므로, 링크를 만드는 대괄호만 막습니다.
     * 굵게·기울임은 모양만 바뀌고 다른 곳으로 이끌지 않습니다.
     * 값에 든 백슬래시도 함께 이스케이프합니다. 그러지 않으면 `\[`가 `\\[`(백슬래시 글자 + 대괄호)가 되어 링크가 다시 살아납니다.
     */
    fun markdown(value: String): String = MARKDOWN_LINK.replace(value) { "\\" + it.value }

    /** Outlook 메일 HTML 본문에 넣는 값입니다. 태그·속성으로 해석되지 않게 이스케이프합니다. */
    fun html(value: String): String = HtmlUtils.htmlEscape(value)

    private val MARKDOWN_LINK = Regex("""[\\\[\]]""")
}
