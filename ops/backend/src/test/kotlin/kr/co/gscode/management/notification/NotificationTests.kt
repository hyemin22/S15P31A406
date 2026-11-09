package kr.co.gscode.management.notification

import kr.co.gscode.common.notification.ExternalMessage
import kr.co.gscode.common.notification.ExternalNotificationChannel
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.NotificationWebhookProperties
import kr.co.gscode.common.notification.OutlookWorkflowChannel
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.management.TestcontainersConfiguration
import kr.co.gscode.management.global.auth.HeaderCurrentMemberProvider
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.repository.NotificationRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.hamcrest.Matchers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.http.MediaType
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 알림 발송 모듈(기능 명세서 9.4.1)과 알림 API(NOTI-01~04)의 통합 테스트입니다.
// 외부 채널은 기록용 가짜 채널로, 비동기 실행기는 같은 스레드에서 도는 실행기로 바꿔 결과를 바로 확인합니다.
// JWT 공개키를 설정하지 않고 로컬 모드를 명시하므로 요청한 회원은 X-Member-Id 헤더로 정합니다.
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration::class, NotificationTests.FakeChannelConfiguration::class)
@SpringBootTest(
    properties = [
        "gscode.notification.retry.delay=1ms",
        "gscode.auth.local-header-auth=true",
        "gscode.notification.portal-base-url=https://portal.example",
        // 아래 FakeChannelConfiguration이 기본 실행기를 직접 넣으므로, Spring Boot가 같은 이름의 실행기를 또 만들지 않게 합니다.
        "spring.task.execution.mode=auto",
    ],
)
@AutoConfigureMockMvc
@RecordApplicationEvents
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

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var webhookProperties: NotificationWebhookProperties

    @Autowired
    lateinit var applicationEvents: ApplicationEvents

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
        fun `담당자와 관리자에게 보내면 각자 플랫폼 알림이 남고 관리자 몫은 Teams에, 담당자 몫은 메일로 보낸다`() {
            sender.send(message(), NotificationRecipients(owners = listOf(owner), admins = true))

            assertEquals(setOf(owner.id, admin.id), notificationRepository.findAll().map { it.recipient.id }.toSet())
            val (teams, mail) = sentEvents()
            assertEquals(setOf(TeamsWorkflowChannel.NAME), teams.channels)
            assertEquals(listOf("관리자"), teams.message.recipientNames)
            assertEquals(emptyList(), teams.message.recipientEmails)
            assertEquals(setOf(OutlookWorkflowChannel.NAME), mail.channels)
            assertEquals(listOf("담당자"), mail.message.recipientNames)
            assertEquals(listOf("m1001@example.com"), mail.message.recipientEmails)
        }

        @Test
        fun `관리자만 받으면 Teams에만 게시하고 메일은 보내지 않는다`() {
            sender.send(message(), NotificationRecipients(admins = true))

            val event = applicationEvents.stream(NotificationSentEvent::class.java).toList().single()
            assertEquals(setOf(TeamsWorkflowChannel.NAME), event.channels)
            assertEquals(listOf("관리자"), event.message.recipientNames)
        }

        @Test
        fun `플랫폼 알림만 남기면 외부 채널로 보내지 않는다`() {
            sender.record(message(), NotificationRecipients(owners = listOf(owner), admins = true))

            assertEquals(2, notificationRepository.count())
            assertEquals(0, applicationEvents.stream(NotificationSentEvent::class.java).count())
        }

        @Test
        fun `퇴사한 담당자의 알림은 관리자에게 돌린다`() {
            val left = member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            sender.send(message(), NotificationRecipients(owners = listOf(left)))

            assertEquals(listOf(admin.id), notificationRepository.findAll().map { it.recipient.id })
            // 돌린 몫은 관리자 몫이라 Teams로 갑니다.
            assertEquals(
                setOf(TeamsWorkflowChannel.NAME),
                applicationEvents
                    .stream(NotificationSentEvent::class.java)
                    .toList()
                    .single()
                    .channels,
            )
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

    /** 운영 관리 화면은 관리자만 열 수 있어, 앱 알림의 담당자 링크는 포털 앱 상세입니다(S15P31A406-331). */
    @Nested
    inner class OwnerLink {
        @Test
        fun `담당자는 포털 링크를, 관리자는 운영 관리 링크를 받는다`() {
            sender.send(appMessage(), NotificationRecipients(owners = listOf(owner), admins = true))

            assertEquals(
                mapOf(owner.id to "/apps/1", admin.id to "/services/1"),
                notificationRepository.findAll().associate { it.recipient.id to it.url },
            )
            val (teams, mail) = sentEvents()
            // Teams(관리자): 운영 관리 링크
            assertEquals(setOf(TeamsWorkflowChannel.NAME), teams.channels)
            assertEquals("/services/1", teams.message.url)
            assertEquals(null, teams.message.linkLabel)
            // Outlook(담당자): 포털 주소
            assertEquals(setOf(OutlookWorkflowChannel.NAME), mail.channels)
            assertEquals("https://portal.example/apps/1", mail.message.url)
            assertEquals(listOf("m1001@example.com"), mail.message.recipientEmails)
            // 포털 링크이므로 설정의 「자세히 보기」 대신 포털 글자를 씁니다.
            assertEquals("포털에서 열기", mail.message.linkLabel)
        }

        @Test
        fun `담당자만 받으면 Teams에는 게시하지 않고 메일만 포털 링크로 보낸다`() {
            sender.send(appMessage(), NotificationRecipients(owners = listOf(owner)))

            val event = applicationEvents.stream(NotificationSentEvent::class.java).toList().single()
            assertEquals(setOf(OutlookWorkflowChannel.NAME), event.channels)
            assertEquals(listOf("담당자"), event.message.recipientNames)
            assertEquals("https://portal.example/apps/1", event.message.url)
        }

        @Test
        fun `관리자인 담당자는 메일도 운영 관리 링크로 받는다`() {
            sender.send(appMessage(), NotificationRecipients(owners = listOf(admin)))

            assertEquals(listOf("/services/1"), notificationRepository.findAll().map { it.url })
            val event = applicationEvents.stream(NotificationSentEvent::class.java).toList().single()
            assertEquals(setOf(OutlookWorkflowChannel.NAME), event.channels)
            assertEquals("/services/1", event.message.url)
        }

        private fun appMessage() = NotificationMessage.forApp("[중단] 매출 대시보드", "관리자가 중단했습니다.", 1)
    }

    private fun sentEvents(): Pair<NotificationSentEvent, NotificationSentEvent> {
        val events = applicationEvents.stream(NotificationSentEvent::class.java).toList()
        assertEquals(2, events.size)
        return events[0] to events[1]
    }

    /** 담당자에게만 보내 메일(Outlook)로 가는 알림을 가짜 채널이 받게 합니다. */
    @Nested
    inner class ExternalChannel {
        @BeforeEach
        fun actAsOutlook() {
            fakeChannel.channelName = OutlookWorkflowChannel.NAME
        }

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
        fun `담당자에게 보낸 알림은 메일 채널로 간다`() {
            sender.send(message(), NotificationRecipients(owners = listOf(owner)))

            assertEquals(listOf("m1001@example.com"), fakeChannel.sent.single().recipientEmails)
        }

        @Test
        fun `외부 채널이 두 번 실패하면 재시도해서 세 번째에 보낸다`() {
            fakeChannel.failTimes = 2

            sender.send(message(), NotificationRecipients(owners = listOf(owner)))

            awaitAttempts(3)
            assertEquals(1, fakeChannel.sent.size)
        }

        @Test
        fun `외부 채널이 계속 실패해도 3회 재시도 후 멈추고 플랫폼 알림은 남는다`() {
            fakeChannel.failTimes = Int.MAX_VALUE

            sender.send(message(), NotificationRecipients(owners = listOf(owner)))

            awaitAttempts(4)
            assertEquals(1, notificationRepository.count())
        }

        @Test
        fun `공통 모듈의 Teams·Outlook 링크는 운영 관리 화면을 가리킨다`() {
            assertEquals("자세히 보기", webhookProperties.linkLabel)
            assertEquals("http://localhost:5173/services/1", webhookProperties.absoluteLink("/services/1"))
        }
    }

    @Nested
    inner class NotificationApi {
        @Test
        fun `NOTI-01은 내 알림을 최신순으로 주고 읽지 않은 수를 함께 준다`() {
            sender.send(message("첫 번째"), NotificationRecipients(owners = listOf(owner)))
            sender.send(message("두 번째"), NotificationRecipients(owners = listOf(owner)))
            sender.send(message("관리자 것"), NotificationRecipients(admins = true))

            mockMvc
                .get("/api/v1/notifications?page=1&size=1") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.length()") { value(1) }
                    jsonPath("$.data[0].title") { value("두 번째") }
                    jsonPath("$.data[0].checkedAt") { value(null) }
                    // API 일시는 KST 오프셋으로 응답합니다(spring.jackson.time-zone=Asia/Seoul).
                    jsonPath("$.data[0].createdAt") { value(Matchers.endsWith("+09:00")) }
                    jsonPath("$.page") { value(1) }
                    jsonPath("$.totalCount") { value(2) }
                    jsonPath("$.unreadCount") { value(2) }
                }
        }

        @Test
        fun `NOTI-02로 읽은 알림은 읽지 않은 목록에서 빠진다`() {
            val id = requireNotNull(sender.send(message(), NotificationRecipients(owners = listOf(owner))).single().id)

            mockMvc
                .patch(
                    "/api/v1/notifications/$id/read",
                ) { header(HEADER, requireNotNull(owner.id)) }
                .andExpect { status { isNoContent() } }

            mockMvc
                .get("/api/v1/notifications?unreadOnly=true") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    jsonPath("$.totalCount") { value(0) }
                    jsonPath("$.unreadCount") { value(0) }
                }
        }

        @Test
        fun `NOTI-02로 남의 알림을 읽으려 하면 ERR-NOTI-01이다`() {
            val id = requireNotNull(sender.send(message(), NotificationRecipients(admins = true)).single().id)

            mockMvc
                .patch("/api/v1/notifications/$id/read") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-NOTI-01") }
                }
        }

        @Test
        fun `NOTI-03은 내 알림만 모두 읽음으로 바꾼다`() {
            sender.send(message(), NotificationRecipients(owners = listOf(owner)))
            sender.send(message(), NotificationRecipients(owners = listOf(owner)))
            sender.send(message(), NotificationRecipients(admins = true))

            mockMvc
                .patch(
                    "/api/v1/notifications/read-all",
                ) { header(HEADER, requireNotNull(owner.id)) }
                .andExpect { status { isNoContent() } }

            assertEquals(0, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(owner.id)))
            assertEquals(1, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(admin.id)))
        }

        @Test
        fun `NOTI-04는 관리자에게 테스트 알림을 보내고 채널별 결과를 준다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.notificationId") { isNumber() }
                    jsonPath("$.data.recipient.memberId") { value(requireNotNull(admin.id)) }
                    jsonPath("$.data.recipient.name") { value("관리자") }
                    jsonPath("$.data.channels[0].channel") { value("PLATFORM") }
                    jsonPath("$.data.channels[0].status") { value("SENT") }
                    jsonPath("$.data.channels[?(@.channel == 'TEAMS')].status") { value("DISABLED") }
                    jsonPath("$.data.channels[?(@.channel == 'OUTLOOK')].status") { value("DISABLED") }
                    jsonPath("$.data.channels[?(@.channel == 'FAKE')].status") { value("SENT") }
                }
            assertEquals(1, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(admin.id)))
        }

        @Test
        fun `NOTI-04에 받는 사람을 주면 그 회원의 알림함과 메일로 보내고 본문에 보낸 관리자를 남긴다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test?memberId=${owner.id}") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.recipient.memberId") { value(requireNotNull(owner.id)) }
                    jsonPath("$.data.recipient.name") { value("담당자") }
                    jsonPath("$.data.channels[0].status") { value("SENT") }
                }

            assertEquals(1, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(owner.id)))
            assertEquals(0, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(admin.id)))
            val sent = fakeChannel.sent.single()
            assertEquals(listOf("담당자"), sent.recipientNames)
            assertEquals(listOf("m1001@example.com"), sent.recipientEmails)
            assertTrue("보낸 사람: 관리자" in sent.content, sent.content)
        }

        @Test
        fun `NOTI-04의 받는 사람이 없는 회원이거나 퇴사자면 400이고 아무것도 보내지 않는다`() {
            val retired = member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            listOf(999_999L to "없는 회원입니다.", requireNotNull(retired.id) to "퇴사한 회원에게는 보낼 수 없습니다.").forEach { (memberId, reason) ->
                mockMvc
                    .post("/api/v1/admin/notifications/test?memberId=$memberId") { header(HEADER, requireNotNull(admin.id)) }
                    .andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("ERR-COMMON-01") }
                        jsonPath("$.error.fields[0].field") { value("memberId") }
                        jsonPath("$.error.fields[0].reason") { value(reason) }
                    }
            }
            assertEquals(0, notificationRepository.count())
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `NOTI-04에서 외부 채널이 실패하면 오류가 아니라 FAILED로 알려 준다`() {
            fakeChannel.failTimes = Int.MAX_VALUE

            mockMvc
                .post("/api/v1/admin/notifications/test") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.channels[?(@.channel == 'FAKE')].status") { value("FAILED") }
                    jsonPath("$.data.channels[?(@.channel == 'FAKE')].detail") { value("IllegalStateException") }
                }
            assertEquals(1, fakeChannel.attempts)
        }

        @Test
        fun `NOTI-04에 채널을 주면 플랫폼 알림 없이 그 채널만 부른다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test?channel=OUTLOOK") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.notificationId") { value(null) }
                    jsonPath("$.data.channels.length()") { value(1) }
                    jsonPath("$.data.channels[0].channel") { value("OUTLOOK") }
                    jsonPath("$.data.channels[0].status") { value("DISABLED") }
                }
            assertEquals(0, notificationRepository.count())
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `NOTI-04에 PLATFORM을 주면 플랫폼 알림만 남기고 외부 채널은 부르지 않는다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test?channel=PLATFORM") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.notificationId") { isNumber() }
                    jsonPath("$.data.channels.length()") { value(1) }
                    jsonPath("$.data.channels[0].channel") { value("PLATFORM") }
                    jsonPath("$.data.channels[0].status") { value("SENT") }
                }
            assertEquals(1, notificationRepository.countByRecipientIdAndCheckedAtIsNull(requireNotNull(admin.id)))
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `NOTI-04의 채널 값이 잘못되면 400이다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test?channel=SLACK") { header(HEADER, requireNotNull(admin.id)) }
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                }
        }

        @Test
        fun `NOTI-04를 관리자가 아닌 사람이 부르면 403이다`() {
            mockMvc
                .post("/api/v1/admin/notifications/test") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
        }

        @Test
        fun `회원을 알 수 없으면 401이다`() {
            mockMvc
                .get("/api/v1/notifications")
                .andExpect {
                    status { isUnauthorized() }
                    jsonPath("$.error.code") { value("ERR-COMMON-02") }
                }
        }

        @Test
        fun `페이지 크기가 100을 넘으면 400이다`() {
            mockMvc
                .get("/api/v1/notifications?size=101") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                    jsonPath("$.error.fields[0].field") { value("size") }
                }
        }

        @Test
        fun `페이지 번호가 상한을 넘으면 500이 아니라 400이다`() {
            mockMvc
                .get("/api/v1/notifications?page=30000000&size=100") { header(HEADER, requireNotNull(owner.id)) }
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                    jsonPath("$.error.fields[0].field") { value("page") }
                }
        }
    }

    /** 관리자 알림 발송(NOTI-05). 외부 채널은 가짜 채널 이름을 TEAMS·OUTLOOK으로 바꿔 켜진 채널로 씁니다. */
    @Nested
    inner class SendApi {
        @Test
        fun `전체 회원에게 플랫폼 알림을 남기고 퇴사자는 뺀다`() {
            member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            send("""{"target":"ALL","channels":["PLATFORM"],"title":"점검 안내","content":"오늘 18시에 점검합니다.","url":"/apps/3"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.recipientCount") { value(2) }
                    jsonPath("$.data.channels.length()") { value(1) }
                    jsonPath("$.data.channels[0].channel") { value("PLATFORM") }
                    jsonPath("$.data.channels[0].status") { value("SENT") }
                    jsonPath("$.data.channels[0].sentCount") { value(2) }
                    jsonPath("$.data.channels[0].failedCount") { value(0) }
                    jsonPath("$.data.channels[0].detail") { value(null) }
                }

            val saved = notificationRepository.findAll()
            assertEquals(setOf(owner.id, admin.id), saved.map { it.recipient.id }.toSet())
            assertTrue(saved.all { it.title == "점검 안내" && it.content == "오늘 18시에 점검합니다." && it.url == "/apps/3" })
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `고른 회원에게만 보내고 겹친 회원 ID는 한 번만 보낸다`() {
            send("""{"target":"MEMBERS","memberIds":[${owner.id},${owner.id}],"channels":["PLATFORM"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.recipientCount") { value(1) }
                    jsonPath("$.data.channels[0].sentCount") { value(1) }
                }

            assertEquals(listOf(owner.id), notificationRepository.findAll().map { it.recipient.id })
            assertEquals(null, notificationRepository.findAll().single().url)
        }

        @Test
        fun `Teams는 받는 사람 수와 관계없이 운영 채널에 한 번 게시하고 대상과 보낸 관리자를 적는다`() {
            fakeChannel.channelName = TeamsWorkflowChannel.NAME
            member("현업자", "1003", MemberRole.DEVELOPER)

            send("""{"target":"ALL","channels":["TEAMS"],"title":"점검 안내","content":"오늘 18시에 점검합니다."}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.recipientCount") { value(3) }
                    jsonPath("$.data.channels.length()") { value(1) }
                    jsonPath("$.data.channels[0].channel") { value("TEAMS") }
                    jsonPath("$.data.channels[0].status") { value("QUEUED") }
                    jsonPath("$.data.channels[0].sentCount") { value(1) }
                }

            val post = fakeChannel.sent.single()
            assertEquals("점검 안내", post.title)
            assertEquals(listOf("전체 회원"), post.recipientNames)
            assertEquals(emptyList(), post.recipientEmails)
            assertTrue(post.content.startsWith("오늘 18시에 점검합니다."), post.content)
            assertTrue("보낸 사람: 관리자" in post.content, post.content)
            // PLATFORM을 고르지 않았으므로 플랫폼 알림은 남기지 않습니다.
            assertEquals(0, notificationRepository.count())
        }

        @Test
        fun `회원을 고르면 Teams 본문의 대상은 인원 수다`() {
            fakeChannel.channelName = TeamsWorkflowChannel.NAME

            send("""{"target":"MEMBERS","memberIds":[${owner.id},${admin.id}],"channels":["TEAMS"],"title":"안내","content":"내용"}""")
                .andExpect { status { isOk() } }

            assertEquals(listOf("2명"), fakeChannel.sent.single().recipientNames)
        }

        @Test
        fun `Outlook은 받는 사람마다 메일을 보내고 메일 주소가 없는 회원은 실패로 센다`() {
            fakeChannel.channelName = OutlookWorkflowChannel.NAME
            val noEmail = memberRepository.save(Member("메일없음", "sso-1004", "", MemberRole.DEVELOPER))

            send(
                """{"target":"MEMBERS","memberIds":[${owner.id},${admin.id},${noEmail.id}],"channels":["OUTLOOK"],""" +
                    """"title":"안내","content":"내용","url":"/apps/3"}""",
            ).andExpect {
                status { isOk() }
                jsonPath("$.data.recipientCount") { value(3) }
                jsonPath("$.data.channels[0].channel") { value("OUTLOOK") }
                jsonPath("$.data.channels[0].status") { value("QUEUED") }
                jsonPath("$.data.channels[0].sentCount") { value(2) }
                jsonPath("$.data.channels[0].failedCount") { value(1) }
                jsonPath("$.data.channels[0].detail") { value("메일 주소가 없는 회원 1명") }
            }

            assertEquals(listOf(listOf("m1001@example.com"), listOf("m9001@example.com")), fakeChannel.sent.map { it.recipientEmails })
            // 포털 경로는 포털 주소를 붙여 「포털에서 열기」로 보냅니다.
            assertTrue(fakeChannel.sent.all { it.url == "https://portal.example/apps/3" && it.linkLabel == "포털에서 열기" })
        }

        @Test
        fun `Outlook 받는 사람이 모두 메일 주소가 없으면 FAILED다`() {
            fakeChannel.channelName = OutlookWorkflowChannel.NAME
            val noEmail = memberRepository.save(Member("메일없음", "sso-1004", " ", MemberRole.DEVELOPER))

            send("""{"target":"MEMBERS","memberIds":[${noEmail.id}],"channels":["OUTLOOK"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.channels[0].status") { value("FAILED") }
                    jsonPath("$.data.channels[0].sentCount") { value(0) }
                    jsonPath("$.data.channels[0].failedCount") { value(1) }
                }
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `webhook URL이 없는 채널은 DISABLED이고 플랫폼 알림은 그대로 남는다`() {
            send("""{"target":"ALL","channels":["OUTLOOK","PLATFORM","TEAMS"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isOk() }
                    // 채널 순서는 요청과 관계없이 플랫폼 알림 · Teams · Outlook입니다.
                    jsonPath("$.data.channels[0].channel") { value("PLATFORM") }
                    jsonPath("$.data.channels[0].status") { value("SENT") }
                    jsonPath("$.data.channels[1].channel") { value("TEAMS") }
                    jsonPath("$.data.channels[1].status") { value("DISABLED") }
                    jsonPath("$.data.channels[1].sentCount") { value(0) }
                    jsonPath("$.data.channels[2].channel") { value("OUTLOOK") }
                    jsonPath("$.data.channels[2].status") { value("DISABLED") }
                }
            assertEquals(2, notificationRepository.count())
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `외부 채널이 계속 실패해도 플랫폼 알림은 남는다`() {
            fakeChannel.channelName = TeamsWorkflowChannel.NAME
            fakeChannel.failTimes = Int.MAX_VALUE

            send("""{"target":"ALL","channels":["PLATFORM","TEAMS"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.channels[1].status") { value("QUEUED") }
                }
            awaitAttempts(4)
            assertEquals(2, notificationRepository.count())
        }

        @Test
        fun `없는 회원이나 퇴사자가 섞이면 400이고 아무것도 보내지 않는다`() {
            fakeChannel.channelName = TeamsWorkflowChannel.NAME
            val retired = member("퇴사자", "1002", MemberRole.DEVELOPER, MemberStatus.INACTIVE)

            send(
                """{"target":"MEMBERS","memberIds":[${owner.id},999999,${retired.id}],"channels":["PLATFORM","TEAMS"],""" +
                    """"title":"안내","content":"내용"}""",
            ).andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("memberIds") }
                jsonPath("$.error.fields[0].reason") { value("없는 회원입니다: 999999") }
                jsonPath("$.error.fields[1].field") { value("memberIds") }
                jsonPath("$.error.fields[1].reason") { value("퇴사한 회원에게는 보낼 수 없습니다: ${retired.id}") }
            }
            assertEquals(0, notificationRepository.count())
            assertEquals(0, fakeChannel.attempts)
        }

        @Test
        fun `회원을 고르지 않으면 400이다`() {
            send("""{"target":"MEMBERS","memberIds":[],"channels":["PLATFORM"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.fields[0].field") { value("memberIds") }
                }
        }

        @Test
        fun `채널이 비었거나 제목·내용·링크가 틀리면 칸별로 400이다`() {
            val longTitle = "가".repeat(201)
            val longContent = "가".repeat(2001)
            send("""{"target":"ALL","channels":[],"title":"$longTitle","content":"$longContent","url":"javascript:alert(1)"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                    jsonPath("$.error.fields[*].field") { value(Matchers.containsInAnyOrder("channels", "title", "content", "url")) }
                }
            send("""{"target":"ALL","channels":["PLATFORM"],"title":" ","content":"","url":"//evil.example"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.fields[*].field") { value(Matchers.containsInAnyOrder("title", "content", "url")) }
                }
            send("""{"target":"ALL","channels":["SLACK"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                }
            assertEquals(0, notificationRepository.count())
        }

        @Test
        fun `한 번에 고를 수 있는 회원은 100명까지다`() {
            val ids = (1..101).joinToString(",")
            send("""{"target":"MEMBERS","memberIds":[$ids],"channels":["PLATFORM"],"title":"안내","content":"내용"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.fields[0].field") { value("memberIds") }
                }
        }

        @Test
        fun `관리자가 아니면 403이다`() {
            send("""{"target":"ALL","channels":["PLATFORM"],"title":"안내","content":"내용"}""", requireNotNull(owner.id))
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            assertEquals(0, notificationRepository.count())
        }

        private fun send(
            body: String,
            memberId: Long = requireNotNull(admin.id),
        ) = mockMvc.post("/api/v1/admin/notifications") {
            header(HEADER, memberId)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
    }

    private fun member(
        name: String,
        fixtureKey: String,
        role: MemberRole,
        status: MemberStatus = MemberStatus.ACTIVE,
    ): Member = memberRepository.save(Member(name, "sso-$fixtureKey", "m$fixtureKey@example.com", role, status))

    private fun message(title: String = "[장애] 매출 대시보드 (PROD)") = NotificationMessage(title, "헬스체크 3회 연속 실패", "/services/1")

    /** 예약된 재시도가 끝날 때까지 기다린 뒤 시도 횟수를 확인합니다. 더 시도하지 않는지도 잠깐 지켜봅니다. */
    private fun awaitAttempts(expected: Int) {
        val deadline =
            System.nanoTime() +
                java.time.Duration
                    .ofSeconds(5)
                    .toNanos()
        while (fakeChannel.attempts < expected && System.nanoTime() < deadline) Thread.sleep(10)
        Thread.sleep(100)
        assertEquals(expected, fakeChannel.attempts)
    }

    /** 외부 채널 대신 받은 알림을 기록합니다. [failTimes]만큼 먼저 실패합니다. */
    class RecordingChannel : ExternalNotificationChannel {
        var channelName = "FAKE"
        override val name get() = channelName
        override val enabled = true
        val sent = CopyOnWriteArrayList<ExternalMessage>()

        // 재시도는 예약한 뒤 다른 스레드에서 보냅니다(S15P31A406-527).
        @Volatile var attempts = 0

        @Volatile var failTimes = 0

        override fun send(message: ExternalMessage) {
            attempts++
            check(attempts > failTimes) { "가짜 채널 실패" }
            sent += message
        }

        fun reset() {
            channelName = "FAKE"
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

    private companion object {
        const val HEADER = HeaderCurrentMemberProvider.MEMBER_ID_HEADER
    }
}
