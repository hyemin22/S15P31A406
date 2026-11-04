package kr.co.gscode.management.notification.service

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.OutlookWorkflowChannel
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.domain.Notification
import kr.co.gscode.management.notification.repository.NotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 운영 관리의 모든 알림이 거치는 발송 모듈입니다(기능 명세서 9.4.1). 관측(A)과 정리(B)가 함께 씁니다.
 *
 * 플랫폼 알림(`notification` 행)은 호출한 쪽 트랜잭션 안에서 저장하므로, 이벤트 기록과 함께 커밋되고 함께 롤백됩니다.
 * 외부 채널(Teams·Outlook)은 커밋된 뒤에만 비동기로 보냅니다.
 *
 * 외부 채널은 받는 사람에 따라 나눕니다(S15P31A406-444). 관리자 몫은 Teams 운영 채널에 한 번 게시하고, 담당자 몫은 Outlook 메일로만 보냅니다.
 * 외부로 알릴 필요가 없는 알림(관리자가 화면에서 결과를 보는 실패, 본인이 한 연장 등)은 [record]로 플랫폼 알림만 남깁니다.
 *
 * 운영 관리 화면은 관리자만 열 수 있으므로, 담당자용 링크([NotificationMessage.ownerUrl])가 있으면 관리자가 아닌 받는 사람에게는 포털 링크를 줍니다.
 * 플랫폼 알림은 그 링크로 남기고, Outlook 메일도 포털 주소로 보냅니다.
 *
 * @param portalBaseUrl 포털 주소(`PORTAL_WEB_BASE_URL`). 비우면 담당자에게 보내는 메일에 링크를 달지 않습니다.
 */
@Service
class NotificationSender(
    private val memberRepository: MemberRepository,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Value("\${gscode.notification.portal-base-url:}") private val portalBaseUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 플랫폼 알림을 남기고, 커밋된 뒤 외부 채널로 보냅니다. 관리자 몫은 Teams에, 담당자 몫은 담당자에게 메일로 보냅니다.
     *
     * @param message 제목·내용·링크. 제목은 [NotificationMessage.title]로 형식을 맞춥니다.
     * @param recipients 받는 사람. 퇴사자는 빼고, 필요하면 관리자에게 돌립니다(돌린 몫은 Teams로 갑니다).
     * @return 남긴 플랫폼 알림. 받을 사람이 없으면 빈 목록이고 외부 채널로도 보내지 않습니다.
     */
    @Transactional
    fun send(
        message: NotificationMessage,
        recipients: NotificationRecipients,
    ): List<Notification> {
        val (owners, admins) = resolveGroups(recipients)
        val saved = save(message, (owners + admins).distinctBy { it.id })
        if (saved.isEmpty()) return saved
        if (admins.isNotEmpty()) publish(message, message.url, admins, emptyList(), TeamsWorkflowChannel.NAME)
        // 관리자인 담당자는 운영 관리 링크로, 나머지 담당자는 포털 링크로 메일을 받습니다.
        val (portalOwners, adminOwners) = owners.partition { message.usesOwnerUrl(it) }
        if (adminOwners.isNotEmpty()) publish(message, message.url, adminOwners, adminOwners, OutlookWorkflowChannel.NAME)
        if (portalOwners.isNotEmpty()) {
            publish(message, portalLink(message.ownerUrl), portalOwners, portalOwners, OutlookWorkflowChannel.NAME, PORTAL_LINK_LABEL)
        }
        return saved
    }

    private fun publish(
        message: NotificationMessage,
        url: String?,
        named: List<Member>,
        mailed: List<Member>,
        channel: String,
        linkLabel: String? = null,
    ) = eventPublisher.publishEvent(
        NotificationSentEvent(
            ExternalMessage(message.title, message.content, url, named.map { it.name }, mailed.map { it.email }, linkLabel),
            setOf(channel),
        ),
    )

    /**
     * 관리자가 직접 쓴 알림(NOTI-05)을 외부 채널 하나로 보냅니다. [send]처럼 호출한 쪽 트랜잭션이 커밋된 뒤 비동기로 보내고, 실패하면 재시도합니다.
     * 링크가 포털 화면 안의 경로면 포털 주소를 붙여 「포털에서 열기」로 보냅니다. `https://` 주소는 그대로 보냅니다.
     *
     * @param recipientNames Teams 본문의 받는 사람
     * @param recipientEmails Outlook 받는 사람 메일 주소
     * @param channel 채널 이름([TeamsWorkflowChannel.NAME] 또는 [OutlookWorkflowChannel.NAME])
     */
    fun publishExternal(
        message: NotificationMessage,
        recipientNames: List<String>,
        recipientEmails: List<String>,
        channel: String,
    ) {
        val portalPath = message.url?.takeIf { it.startsWith("/") }
        val url = if (portalPath != null) portalLink(portalPath) else message.url
        val label = if (portalPath != null) PORTAL_LINK_LABEL else null
        eventPublisher.publishEvent(
            NotificationSentEvent(
                ExternalMessage(message.title, message.content, url, recipientNames, recipientEmails, label),
                setOf(channel),
            ),
        )
    }

    /** 메일은 운영 관리 주소를 앞에 붙이므로, 포털 링크는 절대 주소로 넘깁니다. */
    private fun portalLink(path: String?): String? {
        val base = portalBaseUrl.trimEnd('/')
        return if (path == null || base.isEmpty()) null else base + path
    }

    /**
     * 외부 채널 없이 플랫폼 알림만 남깁니다. 결과를 바로 확인해야 하는 테스트 알림(NOTI-04)과,
     * 받는 사람이 화면에서 결과를 보거나 할 일이 없어 외부로 알리지 않는 알림이 씁니다(S15P31A406-444).
     */
    @Transactional
    fun record(
        message: NotificationMessage,
        recipients: NotificationRecipients,
    ): List<Notification> {
        val (owners, admins) = resolveGroups(recipients)
        return save(message, (owners + admins).distinctBy { it.id })
    }

    private fun save(
        message: NotificationMessage,
        members: List<Member>,
    ): List<Notification> {
        if (members.isEmpty()) {
            log.info("받을 사람이 없어 알림을 남기지 않습니다. title={}", message.title)
            return emptyList()
        }
        return notificationRepository.saveAll(
            members.map {
                Notification(
                    it,
                    message.title,
                    message.content,
                    if (message.usesOwnerUrl(it)) message.ownerUrl else message.url,
                )
            },
        )
    }

    /** 활동 중인 담당자와, 받아야 하면 모든 관리자를 나눠 돌려줍니다. 관리자인 담당자는 양쪽에 모두 들어갈 수 있습니다. */
    private fun resolveGroups(recipients: NotificationRecipients): Pair<List<Member>, List<Member>> {
        val activeOwners = recipients.owners.filter { it.status == MemberStatus.ACTIVE }.distinctBy { it.id }
        val ownerLeft = recipients.owners.any { it.status != MemberStatus.ACTIVE }
        val needAdmins = recipients.admins || (recipients.redirectInactiveOwnersToAdmins && ownerLeft)
        val admins = if (needAdmins) memberRepository.findAllByRoleAndStatus(MemberRole.ADMIN, MemberStatus.ACTIVE) else emptyList()
        return activeOwners to admins
    }

    private companion object {
        /** 담당자 메일의 링크 글자. 설정의 링크 글자(`자세히 보기`)는 관리자가 여는 운영 관리 링크용입니다. */
        const val PORTAL_LINK_LABEL = "포털에서 열기"
    }
}

/**
 * 알림 한 건의 내용입니다.
 *
 * @property url 운영 관리 화면 안의 경로(예: `/services/12`). 관리자가 받는 링크입니다.
 * @property ownerUrl 관리자가 아닌 담당자가 받는 포털 화면 안의 경로(예: `/apps/12`). null이면 모두 [url]을 받습니다.
 */
data class NotificationMessage(
    val title: String,
    val content: String,
    val url: String? = null,
    val ownerUrl: String? = null,
) {
    /** 이 받는 사람에게 담당자용 링크를 줄지입니다. 운영 관리 화면을 열 수 없는(관리자가 아닌) 사람이 받습니다. */
    fun usesOwnerUrl(member: Member): Boolean = ownerUrl != null && member.role != MemberRole.ADMIN

    companion object {
        /**
         * 앱 하나에 관한 알림입니다. 관리자에게는 운영 관리 상세, 담당자에게는 포털 앱 상세를 링크합니다.
         * 현업자 연장 화면의 위치가 정해지면(기능 명세서 미결 4) 사용 확인 알림은 그 화면을 가리키게 바꿉니다.
         */
        fun forApp(
            title: String,
            content: String,
            projectId: Long,
        ): NotificationMessage = NotificationMessage(title, content, "/services/$projectId", "/apps/$projectId")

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
