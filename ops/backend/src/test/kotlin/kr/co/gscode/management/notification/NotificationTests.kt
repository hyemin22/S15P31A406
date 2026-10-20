package kr.co.gscode.management.notification

import kr.co.gscode.management.TestcontainersConfiguration
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.channel.ExternalMessage
import kr.co.gscode.management.notification.channel.ExternalNotificationChannel
import kr.co.gscode.management.notification.repository.NotificationRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 알림 발송 모듈(기능 명세서 9.4.1)의 통합 테스트입니다.
// 외부 채널은 기록용 가짜 채널로, 비동기 실행기는 같은 스레드에서 도는 실행기로 바꿔 결과를 바로 확인합니다.
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration::class, NotificationTests.FakeChannelConfiguration::class)
@SpringBootTest(properties = ["gscode.notification.retry.delay=1ms"])
class NotificationTests {
    @Autowired
    lateinit var sender: NotificationSender

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var notificationRepository: NotificationRepository

    @Autowired
    lateinit var fakeChannel: RecordingChannel

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    private lateinit var owner: Member
    private lateinit var admin: Member

    @BeforeEach
    fun setUp() {
        notificationRepository.deleteAll()
        memberRepository.deleteAll()
        fakeChannel.reset()
        owner = member("담당자", "1001", MemberRole.DEVELOPER)
        admin = member("관리자", "9001", MemberRole.ADMIN)
    }

    @Nested
    inner class Recipients {
        @Test
        fun `담당자와 관리자에게 보내면 각자 플랫폼 알림이 남고 외부 채널에는 한 번 게시한다`() {
            sender.send(message(), NotificationRecipients(owners = listOf(owner), admins = true))

            assertEquals(setOf(owner.id, admin.id), notificationRepository.findAll().map { it.recipient.id }.toSet())
            assertEquals(1, fakeChannel.sent.size)
            assertEquals(listOf("담당자", "관리자"), fakeChannel.sent.single().recipientNames)
        }

        @Test
        fun `퇴사한 담당자의 알림은 관리자에게 돌린다`() {
            val left = member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            sender.send(message(), NotificationRecipients(owners = listOf(left)))

            assertEquals(listOf(admin.id), notificationRepository.findAll().map { it.recipient.id })
        }

        @Test
        fun `DEV 장애처럼 관리자에게 돌리지 않으면 퇴사한 담당자의 알림은 아무도 받지 않는다`() {
            val left = member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            val saved = sender.send(message(), NotificationRecipients(owners = listOf(left), redirectInactiveOwnersToAdmins = false))

            assertTrue(saved.isEmpty())
            assertEquals(0, notificationRepository.count())
            assertTrue(fakeChannel.sent.isEmpty())
        }

        @Test
        fun `관리자가 담당자이기도 하면 알림을 한 번만 받는다`() {
            sender.send(message(), NotificationRecipients(owners = listOf(admin), admins = true))

            assertEquals(1, notificationRepository.count())
        }
    }

    @Nested
    inner class ExternalChannel {
        @Test
        fun `호출한 트랜잭션이 롤백되면 플랫폼 알림도 외부 채널 발송도 없다`() {
            transactionTemplate.executeWithoutResult { status ->
                sender.send(message(), NotificationRecipients(owners = listOf(owner)))
                status.setRollbackOnly()
            }

            assertEquals(0, notificationRepository.count())
            assertTrue(fakeChannel.sent.isEmpty())
        }

        @Test
        fun `외부 채널이 두 번 실패하면 재시도해서 세 번째에 보낸다`() {
            fakeChannel.failTimes = 2

            sender.send(message(), NotificationRecipients(owners = listOf(owner)))

            assertEquals(3, fakeChannel.attempts)
            assertEquals(1, fakeChannel.sent.size)
        }

        @Test
        fun `외부 채널이 계속 실패해도 3회 재시도 후 멈추고 플랫폼 알림은 남는다`() {
            fakeChannel.failTimes = Int.MAX_VALUE

            sender.send(message(), NotificationRecipients(owners = listOf(owner)))

            assertEquals(4, fakeChannel.attempts)
            assertEquals(1, notificationRepository.count())
        }
    }

    private fun member(
        name: String,
        employeeNo: String,
        role: MemberRole,
        status: MemberStatus = MemberStatus.ACTIVE,
    ): Member = memberRepository.save(Member(name, "sso-$employeeNo", employeeNo, "m$employeeNo@example.com", role, status))

    private fun message(title: String = "[장애] 매출 대시보드 (PROD)") = NotificationMessage(title, "헬스체크 3회 연속 실패", "/services/1")

    /** 외부 채널 대신 받은 알림을 기록합니다. [failTimes]만큼 먼저 실패합니다. */
    class RecordingChannel : ExternalNotificationChannel {
        override val name = "FAKE"
        override val enabled = true
        val sent = CopyOnWriteArrayList<ExternalMessage>()
        var attempts = 0
        var failTimes = 0

        override fun send(message: ExternalMessage) {
            attempts++
            check(attempts > failTimes) { "가짜 채널 실패" }
            sent += message
        }

        fun reset() {
            sent.clear()
            attempts = 0
            failTimes = 0
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class FakeChannelConfiguration {
        @Bean
        fun recordingChannel() = RecordingChannel()

        /** 커밋 뒤 외부 발송을 같은 스레드에서 실행해, 요청이 끝나면 결과를 바로 확인할 수 있게 합니다. */
        @Bean(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME)
        fun applicationTaskExecutor(): TaskExecutor = SyncTaskExecutor()
    }
}
