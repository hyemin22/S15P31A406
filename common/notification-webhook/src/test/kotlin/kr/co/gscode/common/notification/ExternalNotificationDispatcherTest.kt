package kr.co.gscode.common.notification

import org.junit.jupiter.api.Test
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 비동기 실행기는 같은 스레드에서 도는 실행기로, 채널은 기록용 가짜 채널로 바꿔 발송·재시도·건너뛰기를 확인합니다.
// 커밋 뒤에만 보내는지는 쓰는 앱의 통합 테스트(운영 관리 NotificationTests, 배포 플랫폼 ReviewResultWebhookTest)가 확인합니다.
class ExternalNotificationDispatcherTest {
    private val properties =
        NotificationWebhookProperties(retry = NotificationWebhookProperties.Retry(maxRetries = 3, delay = Duration.ofMillis(1)))
    private val message = ExternalMessage("「매출 대시보드」 공개 승인", "공개 심사가 승인되었습니다.", "/apps/3", listOf("홍길동"), listOf("hong@example.com"))

    @Test
    fun `켜져 있는 채널마다 한 번씩 보낸다`() {
        val teams = RecordingChannel("TEAMS")
        val outlook = RecordingChannel("OUTLOOK")

        dispatcher(teams, outlook).onNotificationSent(NotificationSentEvent(message))

        assertEquals(listOf(message), teams.sent)
        assertEquals(listOf(message), outlook.sent)
    }

    @Test
    fun `보낼 채널을 정하면 그 채널에만 보낸다`() {
        val teams = RecordingChannel("TEAMS")
        val outlook = RecordingChannel("OUTLOOK")

        dispatcher(teams, outlook).onNotificationSent(NotificationSentEvent(message, channels = setOf(OutlookWorkflowChannel.NAME)))

        assertTrue(teams.sent.isEmpty())
        assertEquals(listOf(message), outlook.sent)
    }

    @Test
    fun `두 번 실패하면 재시도해서 세 번째에 보낸다`() {
        val channel = RecordingChannel("TEAMS", failTimes = 2)

        dispatcher(channel).onNotificationSent(NotificationSentEvent(message))

        assertEquals(3, channel.attempts)
        assertEquals(listOf(message), channel.sent)
    }

    @Test
    fun `재시도를 다 해도 실패하면 로그만 남기고 다른 채널은 보낸다`() {
        val broken = RecordingChannel("TEAMS", failTimes = Int.MAX_VALUE)
        val outlook = RecordingChannel("OUTLOOK")

        dispatcher(broken, outlook).onNotificationSent(NotificationSentEvent(message))

        assertEquals(1 + 3, broken.attempts)
        assertTrue(broken.sent.isEmpty())
        assertEquals(listOf(message), outlook.sent)
    }

    @Test
    fun `받는 쪽이 요청을 거절한 4xx는 재시도하지 않고 429는 재시도한다`() {
        val rejected = RecordingChannel("TEAMS", failTimes = Int.MAX_VALUE, failure = { HttpClientErrorException(HttpStatus.BAD_REQUEST) })
        val throttled = RecordingChannel("OUTLOOK", failTimes = 1, failure = { HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS) })

        dispatcher(rejected, throttled).onNotificationSent(NotificationSentEvent(message))

        assertEquals(1, rejected.attempts)
        assertEquals(2, throttled.attempts)
        assertEquals(listOf(message), throttled.sent)
    }

    @Test
    fun `webhook URL이 비어 있는 채널은 건너뛰고 켜진 채널이 없으면 실행기에 맡기지 않는다`() {
        val executor = CountingExecutor()
        val dispatcher =
            ExternalNotificationDispatcher(
                listOf(TeamsWorkflowChannel(properties), OutlookWorkflowChannel(properties)),
                executor,
                properties,
            )

        dispatcher.onNotificationSent(NotificationSentEvent(message))

        assertEquals(0, executor.count)
    }

    @Test
    fun `한 번 보내기는 채널마다 결과를 돌려주고 꺼진 채널은 DISABLED다`() {
        val teams = RecordingChannel("TEAMS", failTimes = Int.MAX_VALUE)
        val outlook = RecordingChannel("OUTLOOK", enabled = false)
        val fake = RecordingChannel("FAKE")

        val results = dispatcher(teams, outlook, fake).sendOnce(message)

        assertEquals(
            listOf(
                ChannelResult("TEAMS", ChannelStatus.FAILED, "IllegalStateException"),
                ChannelResult("OUTLOOK", ChannelStatus.DISABLED, null),
                ChannelResult("FAKE", ChannelStatus.SENT, null),
            ),
            results,
        )
        assertEquals(1, teams.attempts)
        assertEquals(listOf(ChannelResult("FAKE", ChannelStatus.SENT, null)), dispatcher(teams, outlook, fake).sendOnce(message, "FAKE"))
    }

    @Test
    fun `재시도를 기다리는 동안 실행기를 잡지 않고 정한 간격 뒤에 다시 맡긴다`() {
        val executor = CountingExecutor()
        val scheduled = mutableListOf<Pair<Duration, () -> Unit>>()
        val channel = RecordingChannel("TEAMS", failTimes = 1)
        val dispatcher = ExternalNotificationDispatcher(listOf(channel), executor, properties) { delay, task -> scheduled += delay to task }

        dispatcher.onNotificationSent(NotificationSentEvent(message))

        // 첫 시도가 실패하면 기다리지 않고 돌아오고, 재시도는 예약만 해 둡니다.
        assertEquals(1, executor.count)
        assertEquals(1, channel.attempts)
        assertEquals(listOf(properties.retry.delay), scheduled.map { it.first })
        scheduled.single().second()
        assertEquals(2, executor.count)
        assertEquals(listOf(message), channel.sent)
    }

    @Test
    fun `채널마다 따로 실행기에 맡긴다`() {
        val executor = CountingExecutor()
        ExternalNotificationDispatcher(listOf(RecordingChannel("TEAMS"), RecordingChannel("OUTLOOK")), executor, properties)
            .onNotificationSent(NotificationSentEvent(message))

        assertEquals(2, executor.count)
    }

    private fun dispatcher(vararg channels: ExternalNotificationChannel) =
        ExternalNotificationDispatcher(channels.toList(), SyncTaskExecutor(), properties) { _, task -> task() }

    /** 받은 알림을 기록합니다. [failTimes]만큼 먼저 [failure]로 실패합니다. */
    private class RecordingChannel(
        override val name: String,
        private val failTimes: Int = 0,
        override val enabled: Boolean = true,
        private val failure: () -> Exception = { IllegalStateException("가짜 채널 실패") },
    ) : ExternalNotificationChannel {
        val sent = CopyOnWriteArrayList<ExternalMessage>()
        var attempts = 0

        override fun send(message: ExternalMessage) {
            attempts++
            if (attempts <= failTimes) throw failure()
            sent += message
        }
    }

    private class CountingExecutor : TaskExecutor {
        var count = 0

        override fun execute(task: Runnable) {
            count++
            task.run()
        }
    }
}
