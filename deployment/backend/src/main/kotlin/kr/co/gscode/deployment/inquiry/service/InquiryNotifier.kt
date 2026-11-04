package kr.co.gscode.deployment.inquiry.service

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.OutlookWorkflowChannel
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.repository.InquiryRow
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.notification.domain.Notification
import kr.co.gscode.deployment.notification.repository.NotificationRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Component

/**
 * 문의 알림(S15P31A406-434)입니다. 플랫폼 알림은 문의 처리와 같은 트랜잭션에 남기고, 외부 채널은 커밋 뒤 보냅니다(공통 모듈).
 *
 * - 새 문의: 활성 관리자 모두에게 플랫폼 알림, Teams 채널에 한 건
 * - 관리자 답 · 상태 변경: 작성자에게 플랫폼 알림과 Outlook 메일
 * - 작성자 답 · 글 고치기: 활성 관리자 모두에게 플랫폼 알림
 *
 * 자기가 한 일은 자기에게 알리지 않습니다(관리자가 쓴 문의 등). 알림 제목은 「[문의 #123] 제목」, 링크는 포털 `/inquiries/{inquiryId}`입니다.
 */
@Component
class InquiryNotifier(
    private val notificationRepository: NotificationRepository,
    private val memberRepository: MemberRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    fun received(inquiry: InquiryRow) {
        val admins = activeAdmins(except = inquiry.authorId)
        val content = "${inquiry.authorName}님이 문의를 올렸습니다. 분류: ${inquiry.type.category.label} · ${inquiry.type.label}"
        send(admins, inquiry, content, TeamsWorkflowChannel.NAME)
    }

    fun processed(
        inquiry: InquiryRow,
        actorId: Long,
        reply: String?,
        changedStatus: InquiryStatus?,
    ) {
        if (inquiry.authorId == actorId) return
        val author = memberRepository.findByIdOrNull(inquiry.authorId)?.takeIf { it.isActive } ?: return
        val content =
            listOfNotNull(
                changedStatus?.let { "관리자가 상태를 「${it.label}」(으)로 바꿨습니다." },
                reply?.let { "관리자 답: ${preview(it)}" },
            ).joinToString("\n")
        send(listOf(author), inquiry, content, OutlookWorkflowChannel.NAME)
    }

    fun authorReplied(
        inquiry: InquiryRow,
        reply: String,
    ) {
        val admins = activeAdmins(except = inquiry.authorId)
        send(admins, inquiry, "${inquiry.authorName}님이 답을 달았습니다: ${preview(reply)}", channel = null)
    }

    fun edited(inquiry: InquiryRow) {
        val admins = activeAdmins(except = inquiry.authorId)
        send(admins, inquiry, "${inquiry.authorName}님이 글을 고쳤습니다.", channel = null)
    }

    private fun activeAdmins(except: Long): List<Member> =
        memberRepository.findAllByRoleAndStatus(MemberRole.ADMIN, MemberStatus.ACTIVE).filter { it.id != except }

    /** [channel]이 null이면 플랫폼 알림만 남깁니다. */
    private fun send(
        recipients: List<Member>,
        inquiry: InquiryRow,
        content: String,
        channel: String?,
    ) {
        if (recipients.isEmpty()) return
        val title = "[문의 #${inquiry.inquiryId}] ${inquiry.title}"
        val url = "/inquiries/${inquiry.inquiryId}"
        notificationRepository.saveAll(recipients.map { Notification(it, title, content, url) })
        if (channel == null) return
        val emails = recipients.map { it.email }.filter { it.isNotBlank() }
        eventPublisher.publishEvent(
            NotificationSentEvent(ExternalMessage(title, content, url, recipients.map { it.name }, emails), setOf(channel)),
        )
    }

    /** 답이 길면 앞부분만 싣습니다. 전문은 포털 문의 상세에서 봅니다. */
    private fun preview(text: String): String =
        text.trim().let { if (it.length <= PREVIEW_LENGTH) it else it.take(PREVIEW_LENGTH).trimEnd() + "…" }

    private companion object {
        const val PREVIEW_LENGTH = 200
    }
}
