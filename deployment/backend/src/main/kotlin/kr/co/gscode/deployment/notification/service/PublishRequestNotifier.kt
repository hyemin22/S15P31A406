package kr.co.gscode.deployment.notification.service

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.notification.domain.Notification
import kr.co.gscode.deployment.notification.repository.NotificationRepository
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.publish.domain.PublishRequest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/**
 * 공개 요청(DEP-02)이 들어오면 관리자에게 알립니다(S15P31A406-444). 심사할 일이 생겼다는 알림이라 관리자만 받습니다.
 *
 * 플랫폼 알림은 요청과 같은 트랜잭션에서 관리자마다 남기고, 커밋된 뒤 Teams 운영 채널에 한 번 게시합니다. 메일은 보내지 않습니다.
 * 중단된 앱의 요청은 담당자가 앱을 다시 쓰려는 복구 요청이므로 제목을 「복구 요청」으로 구분합니다.
 * 담당자는 관리자에게 따로 복구를 요청하지 않고 확인용 배포 뒤 공개 요청을 올립니다(S15P31A406-399, S15P31A406-423).
 */
@Component
class PublishRequestNotifier(
    private val memberRepository: MemberRepository,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /** 저장한 [request]를 모든 관리자에게 알립니다. 관리자가 없으면 아무것도 보내지 않습니다. */
    fun notifyRequested(request: PublishRequest): List<Notification> {
        val app = request.app
        val admins = memberRepository.findAllByRoleAndStatus(MemberRole.ADMIN, MemberStatus.ACTIVE)
        if (admins.isEmpty()) return emptyList()
        val restoring = app.status == AppStatus.STOPPED
        val title = "「${app.name}」 ${if (restoring) "복구 요청" else "공개 요청"}"
        val content =
            buildString {
                append(if (restoring) "중단된 앱을 다시 운영하려는 공개 요청입니다." else "공개 심사를 기다리는 요청입니다.")
                append("\n요청자: ${request.requester.name}\n변경 내용: ${preview(request.changeLog)}")
            }
        val url = "/approvals/${request.id}"
        val saved = notificationRepository.saveAll(admins.map { Notification(it, title, content, url) })
        eventPublisher.publishEvent(
            NotificationSentEvent(
                ExternalMessage(title, content, url, admins.map { it.name }, emptyList()),
                setOf(TeamsWorkflowChannel.NAME),
            ),
        )
        return saved
    }

    /** 변경 내용이 길면 앞부분만 싣습니다. 전문은 승인 상세에서 봅니다. */
    private fun preview(changeLog: String): String =
        if (changeLog.length <= CHANGE_LOG_PREVIEW_LENGTH) changeLog else changeLog.take(CHANGE_LOG_PREVIEW_LENGTH).trimEnd() + "…"

    private companion object {
        const val CHANGE_LOG_PREVIEW_LENGTH = 200
    }
}
