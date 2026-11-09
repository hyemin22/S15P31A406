package kr.co.gscode.common.notification

import org.slf4j.LoggerFactory
import org.springframework.core.task.TaskExecutor
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.client.RestClientResponseException
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 외부 채널 발송을 맡습니다(기능 명세서 9.4.1). 운영 관리와 배포 플랫폼이 [NotificationWebhookConfiguration]으로 등록해 함께 씁니다.
 * 실제 알림은 커밋 뒤 비동기로 보내고 실패하면 재시도합니다. 끝내 실패해도 호출한 쪽 처리와 플랫폼 알림에는 영향이 없습니다.
 * 받는 쪽이 요청을 거절한 실패(408·429를 뺀 4xx: 만료된 webhook URL, 잘못된 본문)는 다시 보내도 같으므로 재시도하지 않습니다.
 *
 * 재시도를 기다리는 동안 실행기 스레드를 잡지 않습니다. 기다리며 잡으면 대량 발송(NOTI-05)이 받는 쪽 장애로 재시도할 때
 * 공용 실행기가 모두 묶여 장애 알림 같은 다른 발송이 몇 시간 밀리기 때문입니다(S15P31A406-527). 채널마다 따로 맡겨 한 채널이 느려도 다른 채널은 보냅니다.
 *
 * @param executor 발송을 맡길 실행기. 앱에서는 Spring Boot의 `applicationTaskExecutor`입니다.
 * @param later 재시도를 [Duration] 뒤에 실행기에 다시 맡깁니다. 테스트는 바로 실행하도록 바꿉니다.
 */
class ExternalNotificationDispatcher(
    private val channels: List<ExternalNotificationChannel>,
    private val executor: TaskExecutor,
    private val properties: NotificationWebhookProperties,
    private val later: (Duration, () -> Unit) -> Unit = scheduleOn(RETRY_SCHEDULER),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 알림을 남긴 트랜잭션이 커밋된 뒤 켜져 있는 외부 채널로 보냅니다. 롤백되면 보내지 않습니다.
     * 트랜잭션 밖에서 남긴 알림은 바로 보냅니다(`fallbackExecution`).
     */
    @TransactionalEventListener(fallbackExecution = true)
    fun onNotificationSent(event: NotificationSentEvent) {
        val enabled = channels.filter { it.enabled && (event.channels == null || it.name in event.channels) }
        if (enabled.isEmpty()) return
        enabled.forEach { channel -> executor.execute { attempt(channel, event.message, retried = 0) } }
    }

    /**
     * 결과를 바로 돌려주기 위해 재시도 없이 한 번 보냅니다(NOTI-04 테스트 알림).
     *
     * @param only 이 이름([ExternalNotificationChannel.name])의 채널에만 보냅니다. null이면 모든 외부 채널에 보냅니다.
     */
    fun sendOnce(
        message: ExternalMessage,
        only: String? = null,
    ): List<ChannelResult> =
        channels.filter { only == null || it.name == only }.map { channel ->
            if (!channel.enabled) return@map ChannelResult(channel.name, ChannelStatus.DISABLED, null)
            try {
                channel.send(message)
                ChannelResult(channel.name, ChannelStatus.SENT, null)
            } catch (e: Exception) {
                log.warn("{} 테스트 알림을 보내지 못했습니다.", channel.name, e)
                ChannelResult(channel.name, ChannelStatus.FAILED, failureSummary(e))
            }
        }

    /** 한 번 보내고, 다시 보낼 만한 실패면 [later]로 다음 시도를 예약합니다. 실패해도 예외를 밖으로 내지 않습니다. */
    private fun attempt(
        channel: ExternalNotificationChannel,
        message: ExternalMessage,
        retried: Int,
    ) {
        try {
            channel.send(message)
        } catch (e: Exception) {
            if (retryable(e) && retried < properties.retry.maxRetries) {
                later(properties.retry.delay) { executor.execute { attempt(channel, message, retried + 1) } }
                return
            }
            log.warn(
                "{} 알림을 보내지 못했습니다(재시도 최대 {}회, 받는 쪽이 거절한 4xx는 재시도 안 함). 플랫폼 알림만 남습니다. title={}",
                channel.name,
                properties.retry.maxRetries,
                message.title,
                e,
            )
        }
    }

    /** 다시 보내면 성공할 수 있는 실패인지 봅니다. 받는 쪽이 요청을 거절한 4xx는 408(시간 초과)·429(요청 과다)만 다시 보냅니다. */
    private fun retryable(e: Throwable): Boolean {
        val status = (e as? RestClientResponseException)?.statusCode ?: return true
        return !status.is4xxClientError() || status.value() in RETRYABLE_CLIENT_ERRORS
    }

    /** 응답에 담을 실패 원인입니다. webhook URL 같은 비밀값이 섞이지 않게 상태 코드나 예외 종류만 씁니다. */
    private fun failureSummary(e: Exception): String =
        when (e) {
            is RestClientResponseException -> "HTTP ${e.statusCode.value()}"
            else -> e.javaClass.simpleName
        }

    private companion object {
        val RETRYABLE_CLIENT_ERRORS = setOf(408, 429)

        /** 재시도 예약만 맡는 스레드 하나. 보내는 일은 실행기가 하므로 예약은 가볍습니다. 서버가 꺼지면 함께 끝납니다. */
        val RETRY_SCHEDULER: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { Thread(it, "notification-retry").apply { isDaemon = true } }

        fun scheduleOn(scheduler: ScheduledExecutorService): (Duration, () -> Unit) -> Unit =
            { delay, task -> scheduler.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS) }
    }
}

/** 채널 하나의 발송 결과입니다(NOTI-04 응답). */
data class ChannelResult(
    val channel: String,
    val status: ChannelStatus,
    val detail: String?,
)

enum class ChannelStatus { SENT, FAILED, DISABLED }
