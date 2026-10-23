package kr.co.gscode.management.notification.service

import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.channel.ExternalMessage
import kr.co.gscode.management.notification.channel.NotificationSentEvent
import kr.co.gscode.management.notification.domain.Notification
import kr.co.gscode.management.notification.repository.NotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 운영 관리의 모든 알림이 거치는 발송 모듈입니다(기능 명세서 9.4.1). 관측(A)과 정리(B)가 함께 씁니다.
 *
 * 플랫폼 알림(`notification` 행)은 호출한 쪽 트랜잭션 안에서 저장하므로, 이벤트 기록과 함께 커밋되고 함께 롤백됩니다.
 * 외부 채널(Teams·Outlook)은 커밋된 뒤에만 비동기로 보냅니다.
 */
@Service
class NotificationSender(
    private val memberRepository: MemberRepository,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 플랫폼 알림을 남기고, 커밋된 뒤 외부 채널로 보냅니다.
     *
     * @param message 제목·내용·링크. 제목은 [NotificationMessage.title]로 형식을 맞춥니다.
     * @param recipients 받는 사람. 퇴사자는 빼고, 필요하면 관리자에게 돌립니다.
     * @return 남긴 플랫폼 알림. 받을 사람이 없으면 빈 목록이고 외부 채널로도 보내지 않습니다.
     */
    @Transactional
    fun send(
        message: NotificationMessage,
        recipients: NotificationRecipients,
    ): List<Notification> {
        val saved = record(message, recipients)
        if (saved.isNotEmpty()) {
            val recipients = saved.map { it.recipient }
            eventPublisher.publishEvent(
                NotificationSentEvent(
                    ExternalMessage(message.title, message.content, message.url, recipients.map { it.name }, recipients.map { it.email }),
                ),
            )
        }
        return saved
    }

    /** 외부 채널 없이 플랫폼 알림만 남깁니다. 결과를 바로 확인해야 하는 테스트 알림(NOTI-04)이 씁니다. */
    @Transactional
    fun record(
        message: NotificationMessage,
        recipients: NotificationRecipients,
    ): List<Notification> {
        val members = resolve(recipients)
        if (members.isEmpty()) {
            log.info("받을 사람이 없어 알림을 남기지 않습니다. title={}", message.title)
            return emptyList()
        }
        return notificationRepository.saveAll(members.map { Notification(it, message.title, message.content, message.url) })
    }

    private fun resolve(recipients: NotificationRecipients): List<Member> {
        val activeOwners = recipients.owners.filter { it.status == MemberStatus.ACTIVE }
        val ownerLeft = recipients.owners.any { it.status != MemberStatus.ACTIVE }
        val needAdmins = recipients.admins || (recipients.redirectInactiveOwnersToAdmins && ownerLeft)
        val admins = if (needAdmins) memberRepository.findAllByRoleAndStatus(MemberRole.ADMIN, MemberStatus.ACTIVE) else emptyList()
        return (activeOwners + admins).distinctBy { it.id }
    }
}

/**
 * 알림 한 건의 내용입니다.
 *
 * @property url 운영 관리 화면 안의 경로(예: `/services/12`). 상세 또는 연장 화면을 가리킵니다.
 */
data class NotificationMessage(
    val title: String,
    val content: String,
    val url: String? = null,
) {
    companion object {
        /** 기능 명세서 9.4.1의 제목 형식 `[종류] {앱}` 또는 `[종류] {앱} ({환경})`입니다. */
        fun title(
            kind: String,
            appName: String,
            env: String? = null,
        ): String = if (env == null) "[$kind] $appName" else "[$kind] $appName ($env)"
    }
}

/**
 * 알림을 받을 사람입니다(기능 명세서 9.4.1 수신자 표).
 *
 * @property owners 담당자. 담당 변경처럼 이전·새 담당자 두 명일 수 있습니다.
 * @property admins 모든 관리자에게도 보낼지입니다.
 * @property redirectInactiveOwnersToAdmins 퇴사한 담당자 몫을 관리자에게 돌릴지입니다. DEV 장애·복구 알림만 `false`입니다(9.1.5).
 */
data class NotificationRecipients(
    val owners: List<Member> = emptyList(),
    val admins: Boolean = false,
    val redirectInactiveOwnersToAdmins: Boolean = true,
)
