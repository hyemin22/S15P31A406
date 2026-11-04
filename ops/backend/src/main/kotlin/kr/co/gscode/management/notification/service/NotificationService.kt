package kr.co.gscode.management.notification.service

import kr.co.gscode.common.notification.ChannelResult
import kr.co.gscode.common.notification.ChannelStatus
import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.ExternalNotificationChannel
import kr.co.gscode.common.notification.ExternalNotificationDispatcher
import kr.co.gscode.management.global.auth.CurrentMemberProvider
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.dto.NotificationChannel
import kr.co.gscode.management.notification.dto.NotificationItem
import kr.co.gscode.management.notification.dto.NotificationPageResponse
import kr.co.gscode.management.notification.dto.NotificationTarget
import kr.co.gscode.management.notification.dto.SendChannelResult
import kr.co.gscode.management.notification.dto.SendNotificationRequest
import kr.co.gscode.management.notification.dto.SendNotificationResponse
import kr.co.gscode.management.notification.dto.SendStatus
import kr.co.gscode.management.notification.dto.TestNotificationResponse
import kr.co.gscode.management.notification.dto.TestRecipient
import kr.co.gscode.management.notification.repository.NotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/** 내 알림 조회·읽음 처리(NOTI-01~03)와 관리자의 테스트 알림(NOTI-04)·알림 발송(NOTI-05)입니다. */
@Service
@Transactional(readOnly = true)
class NotificationService(
    private val currentMemberProvider: CurrentMemberProvider,
    private val notificationRepository: NotificationRepository,
    private val memberRepository: MemberRepository,
    private val notificationSender: NotificationSender,
    private val dispatcher: ExternalNotificationDispatcher,
    private val externalChannels: List<ExternalNotificationChannel>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 로그인한 사람의 알림을 최신순으로 돌려줍니다(NOTI-01).
     *
     * @param page 1부터 시작하는 페이지 번호
     */
    fun getMyNotifications(
        unreadOnly: Boolean,
        page: Int,
        size: Int,
    ): NotificationPageResponse {
        val memberId = currentMemberProvider.currentMemberId()
        val pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")))
        val result =
            if (unreadOnly) {
                notificationRepository.findByRecipientIdAndCheckedAtIsNull(memberId, pageable)
            } else {
                notificationRepository.findByRecipientId(memberId, pageable)
            }
        return NotificationPageResponse(
            data = result.content.map(NotificationItem::from),
            page = page,
            totalCount = result.totalElements,
            unreadCount = notificationRepository.countByRecipientIdAndCheckedAtIsNull(memberId),
        )
    }

    /**
     * 내 알림 하나를 읽음으로 표시합니다(NOTI-02). 이미 읽었으면 그대로 둡니다.
     *
     * @throws BusinessException 내 알림이 아니거나 없을 때 (404, ERR-NOTI-01)
     */
    @Transactional
    fun markRead(notificationId: Long) {
        val memberId = currentMemberProvider.currentMemberId()
        val notification =
            notificationRepository.findByIdAndRecipientId(notificationId, memberId)
                ?: throw BusinessException(ErrorCode.NOTIFICATION_NOT_FOUND)
        notification.markRead(OffsetDateTime.now())
    }

    /** 읽지 않은 내 알림을 모두 읽음으로 표시합니다(NOTI-03). */
    @Transactional
    fun markAllRead() {
        notificationRepository.markAllRead(currentMemberProvider.currentMemberId(), OffsetDateTime.now())
    }

    /**
     * 테스트 알림을 보내고 채널별 결과를 돌려줍니다(NOTI-04).
     * 받는 사람을 고르면 그 회원의 플랫폼 알림함과 메일로 보내고, 고르지 않으면 요청한 관리자 본인에게 보냅니다.
     * Teams는 운영 채널 하나에 게시하므로 본문의 받는 사람 이름만 바뀝니다. 본문에는 보낸 관리자를 남깁니다.
     * 플랫폼 알림을 먼저 커밋한 뒤 외부 채널을 재시도 없이 한 번 부르므로, 트랜잭션 밖에서 실행합니다.
     * 채널을 고르면 그 채널 하나만 보냅니다. Teams·Outlook만 보내면 플랫폼 알림은 남기지 않습니다.
     *
     * @param channel 하나만 보낼 채널. null이면 플랫폼 알림과 모든 외부 채널
     * @param memberId 받는 회원 ID. null이면 요청한 관리자 본인
     * @throws BusinessException 회원이 없을 때 (401, ERR-COMMON-02), 활동 중인 관리자가 아닐 때 (403, ERR-COMMON-03),
     *   받는 회원이 없거나 퇴사자일 때 (400, ERR-COMMON-01, fields: memberId)
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun sendTest(
        channel: NotificationChannel? = null,
        memberId: Long? = null,
    ): TestNotificationResponse {
        val member = currentAdmin()
        val recipient = if (memberId == null || memberId == member.id) member else testRecipient(memberId)
        val to = TestRecipient(checkNotNull(recipient.id), recipient.name)

        val message = NotificationMessage(TEST_TITLE, "GSCode 알림 채널 연동을 확인하는 테스트 알림입니다. 보낸 사람: ${member.name}", TEST_URL)
        val external = ExternalMessage(message.title, message.content, message.url, listOf(recipient.name), listOf(recipient.email))
        val externalOnly = channel?.takeIf { it != NotificationChannel.PLATFORM }
        if (externalOnly != null) return TestNotificationResponse(null, to, dispatcher.sendOnce(external, externalOnly.name))

        val saved = notificationSender.record(message, NotificationRecipients(owners = listOf(recipient)))
        val platform =
            ChannelResult(NotificationChannel.PLATFORM.name, if (saved.isEmpty()) ChannelStatus.FAILED else ChannelStatus.SENT, null)
        val externals = if (channel == NotificationChannel.PLATFORM) emptyList() else dispatcher.sendOnce(external)
        return TestNotificationResponse(saved.firstOrNull()?.id, to, listOf(platform) + externals)
    }

    /**
     * 관리자가 직접 쓴 알림을 고른 회원(또는 전체 회원)에게 고른 채널로 보냅니다(NOTI-05).
     * 플랫폼 알림은 이 트랜잭션에서 받는 사람마다 남깁니다. Teams·Outlook은 실제 알림처럼 커밋 뒤 비동기로 보내고 실패하면 재시도하므로(9.4.1),
     * 응답의 외부 채널 결과는 맡긴 수(`QUEUED`)이고 끝내 실패한 것은 서버 로그에만 남습니다. 받는 사람이 많아도 요청이 외부 채널을 기다리지 않습니다.
     * Teams는 운영 채널 하나에 받는 사람 수와 관계없이 한 번 게시하고(본문에 대상과 보낸 관리자), Outlook은 받는 사람마다 메일 한 통을 보냅니다.
     *
     * @throws BusinessException 회원이 없을 때 (401, ERR-COMMON-02), 활동 중인 관리자가 아닐 때 (403, ERR-COMMON-03),
     *   고른 회원이 없거나 없는 회원·퇴사자가 섞였을 때 (400, ERR-COMMON-01, fields: memberIds)
     */
    @Transactional
    fun send(request: SendNotificationRequest): SendNotificationResponse {
        val admin = currentAdmin()
        val target = requireNotNull(request.target)
        val recipients =
            when (target) {
                NotificationTarget.ALL -> memberRepository.findAllByStatus(MemberStatus.ACTIVE)
                NotificationTarget.MEMBERS -> selectedMembers(request.memberIds.orEmpty())
            }
        val message = NotificationMessage(requireNotNull(request.title).trim(), requireNotNull(request.content).trim(), request.url)
        val channels = requireNotNull(request.channels)
        val results =
            NotificationChannel.entries.filter { it in channels }.map { channel ->
                when (channel) {
                    NotificationChannel.PLATFORM -> {
                        val saved = notificationSender.record(message, NotificationRecipients(owners = recipients))
                        SendChannelResult(channel, SendStatus.SENT, saved.size, 0, null)
                    }
                    NotificationChannel.TEAMS -> {
                        disabledResult(channel) ?: run {
                            val audience = if (target == NotificationTarget.ALL) "전체 회원" else "${recipients.size}명"
                            val post = message.copy(content = "${message.content}\n\n보낸 사람: ${admin.name}")
                            notificationSender.publishExternal(post, listOf(audience), emptyList(), channel.name)
                            SendChannelResult(channel, SendStatus.QUEUED, 1, 0, null)
                        }
                    }
                    NotificationChannel.OUTLOOK -> disabledResult(channel) ?: mail(message, recipients)
                }
            }
        log.info(
            "관리자 알림을 보냈습니다. adminId={}, target={}, recipientCount={}, channels={}",
            admin.id,
            target,
            recipients.size,
            results.joinToString { "${it.channel}:${it.status}(${it.sentCount}/${it.failedCount})" },
        )
        return SendNotificationResponse(recipients.size, results)
    }

    /** 받는 사람마다 메일을 한 통씩 맡깁니다. 다른 받는 사람의 주소가 보이지 않고, 한 사람의 주소가 거절돼도 나머지는 갑니다. */
    private fun mail(
        message: NotificationMessage,
        recipients: List<Member>,
    ): SendChannelResult {
        val (mailable, noEmail) = recipients.partition { it.email.isNotBlank() }
        mailable.forEach {
            notificationSender.publishExternal(
                message,
                listOf(it.name),
                listOf(it.email),
                NotificationChannel.OUTLOOK.name,
            )
        }
        val status = if (mailable.isEmpty()) SendStatus.FAILED else SendStatus.QUEUED
        val detail = if (noEmail.isEmpty()) null else "메일 주소가 없는 회원 ${noEmail.size}명"
        return SendChannelResult(NotificationChannel.OUTLOOK, status, mailable.size, noEmail.size, detail)
    }

    /** webhook URL이 없어 꺼진 채널이면 `DISABLED` 결과를, 켜져 있으면 null을 돌려줍니다. */
    private fun disabledResult(channel: NotificationChannel): SendChannelResult? =
        if (externalChannels.any { it.name == channel.name && it.enabled }) {
            null
        } else {
            SendChannelResult(channel, SendStatus.DISABLED, 0, 0, null)
        }

    // 없는 회원·퇴사자는 알림을 받지 않으므로 고를 수 없습니다(NOTI-04, 담당 변경 OPS-12와 같은 규칙).
    private fun selectedMembers(memberIds: List<Long>): List<Member> {
        val ids = memberIds.distinct()
        if (ids.isEmpty()) throw invalidMemberIds(listOf("받는 회원을 한 명 이상 고르세요."))
        val found = memberRepository.findAllById(ids).associateBy { it.id }
        val missing = ids.filter { it !in found }
        val retired = ids.filter { found[it]?.status == MemberStatus.INACTIVE }
        val reasons =
            listOfNotNull(
                missing.takeIf { it.isNotEmpty() }?.let { "없는 회원입니다: ${it.joinToString()}" },
                retired.takeIf { it.isNotEmpty() }?.let { "퇴사한 회원에게는 보낼 수 없습니다: ${it.joinToString()}" },
            )
        if (reasons.isNotEmpty()) throw invalidMemberIds(reasons)
        return ids.map { found.getValue(it) }
    }

    private fun invalidMemberIds(reasons: List<String>) =
        BusinessException(ErrorCode.INVALID_REQUEST, reasons.map { ErrorResponse.FieldError("memberIds", it) })

    /** 요청한 사람이 활동 중인 관리자인지 DB의 현재 역할로 한 번 더 확인합니다(보안 설정은 토큰 역할로 먼저 막음). */
    private fun currentAdmin(): Member {
        val member =
            memberRepository.findById(currentMemberProvider.currentMemberId()).orElse(null)
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN || member.status != MemberStatus.ACTIVE) throw BusinessException(ErrorCode.FORBIDDEN)
        return member
    }

    // 퇴사자는 알림을 받지 않으므로 고를 수 없습니다(담당 변경 OPS-12와 같은 규칙).
    private fun testRecipient(memberId: Long): Member {
        val recipient = memberRepository.findById(memberId).orElse(null)
        val reason =
            when {
                recipient == null -> "없는 회원입니다."
                recipient.status != MemberStatus.ACTIVE -> "퇴사한 회원에게는 보낼 수 없습니다."
                else -> null
            }
        if (reason != null) throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("memberId", reason)))
        return checkNotNull(recipient)
    }

    private companion object {
        const val TEST_TITLE = "[테스트] 알림 발송 확인"
        const val TEST_URL = "/notifications"
    }
}
