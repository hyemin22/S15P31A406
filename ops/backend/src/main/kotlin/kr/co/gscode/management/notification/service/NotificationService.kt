package kr.co.gscode.management.notification.service

import kr.co.gscode.management.global.auth.CurrentMemberProvider
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.channel.ChannelResult
import kr.co.gscode.management.notification.channel.ChannelStatus
import kr.co.gscode.management.notification.channel.ExternalMessage
import kr.co.gscode.management.notification.channel.ExternalNotificationDispatcher
import kr.co.gscode.management.notification.dto.NotificationItem
import kr.co.gscode.management.notification.dto.NotificationPageResponse
import kr.co.gscode.management.notification.dto.TestChannel
import kr.co.gscode.management.notification.dto.TestNotificationResponse
import kr.co.gscode.management.notification.dto.TestRecipient
import kr.co.gscode.management.notification.repository.NotificationRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/** 내 알림 조회·읽음 처리(NOTI-01~03)와 관리자의 테스트 알림(NOTI-04)입니다. */
@Service
@Transactional(readOnly = true)
class NotificationService(
    private val currentMemberProvider: CurrentMemberProvider,
    private val notificationRepository: NotificationRepository,
    private val memberRepository: MemberRepository,
    private val notificationSender: NotificationSender,
    private val dispatcher: ExternalNotificationDispatcher,
) {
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
        channel: TestChannel? = null,
        memberId: Long? = null,
    ): TestNotificationResponse {
        val member =
            memberRepository.findById(currentMemberProvider.currentMemberId()).orElse(null)
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN || member.status != MemberStatus.ACTIVE) throw BusinessException(ErrorCode.FORBIDDEN)
        val recipient = if (memberId == null || memberId == member.id) member else testRecipient(memberId)
        val to = TestRecipient(checkNotNull(recipient.id), recipient.name)

        val message = NotificationMessage(TEST_TITLE, "운영 관리 알림 채널 연동을 확인하는 테스트 알림입니다. 보낸 사람: ${member.name}", TEST_URL)
        val external = ExternalMessage(message.title, message.content, message.url, listOf(recipient.name), listOf(recipient.email))
        val externalOnly = channel?.takeIf { it != TestChannel.PLATFORM }
        if (externalOnly != null) return TestNotificationResponse(null, to, dispatcher.sendOnce(external, externalOnly.name))

        val saved = notificationSender.record(message, NotificationRecipients(owners = listOf(recipient)))
        val platform = ChannelResult(TestChannel.PLATFORM.name, if (saved.isEmpty()) ChannelStatus.FAILED else ChannelStatus.SENT, null)
        val externals = if (channel == TestChannel.PLATFORM) emptyList() else dispatcher.sendOnce(external)
        return TestNotificationResponse(saved.firstOrNull()?.id, to, listOf(platform) + externals)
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
