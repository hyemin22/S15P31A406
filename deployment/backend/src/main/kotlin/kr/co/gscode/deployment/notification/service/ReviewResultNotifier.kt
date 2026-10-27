package kr.co.gscode.deployment.notification.service

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.deployment.notification.domain.Notification
import kr.co.gscode.deployment.notification.repository.NotificationRepository
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/**
 * 공개 심사 결과(승인·보완 요청·반려)를 플랫폼 알림으로 남기고 Teams·Outlook으로 보냅니다(S15P31A406-274, S15P31A406-275).
 *
 * 플랫폼 알림은 판정과 같은 트랜잭션에서 저장하므로 승인이 롤백되면 알림도 남지 않습니다.
 * 받는 사람은 요청자와 앱 담당자이고, 같은 사람이면 한 건만 남깁니다. 퇴사 등으로 활동 중이 아닌 회원과 판정한 승인자 본인은 뺍니다.
 * Teams·Outlook은 같은 제목·내용·링크를 판정이 커밋된 뒤 비동기로 보냅니다(공통 모듈 `common/notification-webhook`).
 * 운영 관리 알림과 같이 받는 사람이 없으면 보내지 않고, 발송이 실패해도 판정에는 영향이 없습니다.
 */
@Component
class ReviewResultNotifier(
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /** 판정을 기록한 [request]의 결과를 알립니다. */
    fun notify(
        request: PublishRequest,
        decision: ReviewDecision,
    ): List<Notification> {
        val app = request.app
        val recipients =
            listOf(request.requester, app.owner)
                .distinctBy { it.id }
                .filter { it.isActive && it.id != request.reviewer?.id }
        val title = "「${app.name}」 ${decision.label()}"
        val content = content(decision, request.reviewerComment)
        val url = "/apps/${app.id}"
        val saved = notificationRepository.saveAll(recipients.map { Notification(it, title, content, url) })
        if (recipients.isNotEmpty()) {
            val emails = recipients.map { it.email }.filter { it.isNotBlank() }
            eventPublisher.publishEvent(NotificationSentEvent(ExternalMessage(title, content, url, recipients.map { it.name }, emails)))
        }
        return saved
    }

    private fun ReviewDecision.label(): String =
        when (this) {
            ReviewDecision.APPROVE -> "공개 승인"
            ReviewDecision.REQUEST_CHANGES -> "보완 요청"
            ReviewDecision.REJECT -> "반려"
        }

    private fun content(
        decision: ReviewDecision,
        comment: String?,
    ): String {
        val lead =
            when (decision) {
                ReviewDecision.APPROVE -> "공개 심사가 승인되어 사내에 공개되었습니다."
                ReviewDecision.REQUEST_CHANGES -> "공개 심사에서 보완을 요청받았습니다. 고친 뒤 다시 공개 요청해 주세요."
                ReviewDecision.REJECT -> "공개 심사가 반려되었습니다."
            }
        return if (comment == null) lead else "$lead\n심사 의견: ${preview(comment)}"
    }

    /** 의견이 길면 앞부분만 싣습니다. 전문은 앱 상세의 진행 단계에서 봅니다. */
    private fun preview(comment: String): String =
        if (comment.length <= COMMENT_PREVIEW_LENGTH) comment else comment.take(COMMENT_PREVIEW_LENGTH).trimEnd() + "…"

    private companion object {
        const val COMMENT_PREVIEW_LENGTH = 200
    }
}
