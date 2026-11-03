package kr.co.gscode.deployment.notification.service

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.OutlookWorkflowChannel
import kr.co.gscode.deployment.notification.domain.Notification
import kr.co.gscode.deployment.notification.repository.NotificationRepository
import kr.co.gscode.deployment.publish.domain.PromotionStep
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/**
 * 공개 심사 결과(승인·보완 요청)를 플랫폼 알림으로 남기고 Teams·Outlook으로 보냅니다(S15P31A406-274, S15P31A406-275).
 *
 * 플랫폼 알림은 판정과 같은 트랜잭션에서 저장하므로 승인이 롤백되면 알림도 남지 않습니다.
 * 받는 사람은 요청자와 앱 담당자이고, 같은 사람이면 한 건만 남깁니다. 퇴사 등으로 활동 중이 아닌 회원과 판정한 승인자 본인은 뺍니다.
 * 외부 채널은 받는 사람에게 메일(Outlook)로만 판정이 커밋된 뒤 비동기로 보냅니다(공통 모듈 `common/notification-webhook`).
 * Teams 운영 채널은 관리자가 할 일만 받으므로 심사 결과는 올리지 않습니다(S15P31A406-444).
 * 운영 관리 알림과 같이 받는 사람이 없으면 보내지 않고, 발송이 실패해도 판정에는 영향이 없습니다.
 *
 * 앱 DB를 쓰는 앱의 승인은 공개 DB 전환이 끝난 뒤 승인 알림을 보내고, 전환이 실패하면 승인자에게도 플랫폼 알림으로 실패를 알립니다(ADR 0035 6절).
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
            eventPublisher.publishEvent(
                NotificationSentEvent(ExternalMessage(title, content, url, recipients.map { it.name }, emails), MAIL_ONLY),
            )
        }
        return saved
    }

    /**
     * 공개 승인 전환이 실패해 「승인되었으나 … 실패로 거부됨」으로 끝난 [request]를 요청자·앱 담당자·승인자에게 알립니다.
     * 승인자는 승인 상세, 나머지는 앱 상세로 이동합니다. 같은 트랜잭션에서 플랫폼 알림을 남기고, 커밋된 뒤 요청자·담당자에게만 메일로 보냅니다.
     * 승인자는 승인 뒤 할 일이 없으므로 플랫폼 알림만 받습니다(S15P31A406-444).
     */
    fun notifyPromotionFailed(request: PublishRequest): List<Notification> {
        val app = request.app
        val title = "「${app.name}」 ${promotionFailureLabel(request.promotionStep)}"
        val content =
            "공개 심사는 승인되었으나 ${promotionFailureReason(request.promotionStep)}로 공개하지 못했습니다. " +
                "지금 공개 중인 버전과 공개 DB, 확인용 배포는 그대로입니다. 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올려 주세요."
        val reviewer = request.reviewer?.takeIf { it.isActive }
        val makers = listOf(request.requester, app.owner).distinctBy { it.id }.filter { it.isActive && it.id != reviewer?.id }
        val saved =
            notificationRepository.saveAll(
                makers.map { Notification(it, title, content, "/apps/${app.id}") } +
                    listOfNotNull(reviewer).map { Notification(it, title, content, "/approvals/${request.id}") },
            )
        if (makers.isNotEmpty()) {
            val emails = makers.map { it.email }.filter { it.isNotBlank() }
            eventPublisher.publishEvent(
                NotificationSentEvent(ExternalMessage(title, content, "/apps/${app.id}", makers.map { it.name }, emails), MAIL_ONLY),
            )
        }
        return saved
    }

    private fun ReviewDecision.label(): String =
        when (this) {
            ReviewDecision.APPROVE -> "공개 승인"
            ReviewDecision.REQUEST_CHANGES -> "보완 요청"
        }

    private fun content(
        decision: ReviewDecision,
        comment: String?,
    ): String {
        val lead =
            when (decision) {
                ReviewDecision.APPROVE -> "공개 심사가 승인되어 사내에 공개되었습니다."
                ReviewDecision.REQUEST_CHANGES -> "공개 심사에서 보완을 요청받았습니다. 고친 뒤 다시 공개 요청해 주세요."
            }
        return if (comment == null) lead else "$lead\n심사 의견: ${preview(comment)}"
    }

    /** 의견이 길면 앞부분만 싣습니다. 전문은 앱 상세의 진행 단계에서 봅니다. */
    private fun preview(comment: String): String =
        if (comment.length <= COMMENT_PREVIEW_LENGTH) comment else comment.take(COMMENT_PREVIEW_LENGTH).trimEnd() + "…"

    companion object {
        private const val COMMENT_PREVIEW_LENGTH = 200
        private val MAIL_ONLY = setOf(OutlookWorkflowChannel.NAME)

        /** 앱 상세·승인 상세와 같은 「승인되었으나 … 실패로 거부됨」 문구입니다. */
        fun promotionFailureLabel(step: PromotionStep?): String = "승인되었으나 ${promotionFailureReason(step)}로 거부됨"

        /** 실패한 단계의 쉬운 말입니다. 마이그레이션(Flyway) 실패와 새 버전 기동 실패를 나누고, 나머지는 공개 DB 준비 실패입니다. */
        fun promotionFailureReason(step: PromotionStep?): String =
            when (step) {
                PromotionStep.MIGRATE -> "마이그레이션 실패"
                PromotionStep.RESTART, PromotionStep.SWITCH_ROUTE -> "새 버전 기동 실패"
                else -> "공개 DB 준비 실패"
            }
    }
}
