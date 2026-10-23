package kr.co.gscode.management.notification.channel

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.core.retry.RetryException
import org.springframework.core.retry.RetryPolicy
import org.springframework.core.retry.RetryTemplate
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.client.RestClientResponseException

/**
 * 외부 채널 발송을 맡습니다(기능 명세서 9.4.1).
 * 실제 알림은 커밋 뒤 비동기로 보내고 실패하면 재시도합니다. 끝내 실패해도 호출한 쪽 처리와 플랫폼 알림에는 영향이 없습니다.
 */
@Component
class ExternalNotificationDispatcher(
    private val channels: List<ExternalNotificationChannel>,
    @param:Qualifier(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME)
    private val executor: TaskExecutor,
    private val properties: NotificationProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val retryTemplate =
        RetryTemplate(
            RetryPolicy
                .builder()
                .maxRetries(properties.retry.maxRetries)
                .delay(properties.retry.delay)
                .build(),
        )

    /**
     * 알림을 남긴 트랜잭션이 커밋된 뒤 켜져 있는 외부 채널로 보냅니다. 롤백되면 보내지 않습니다.
     * 트랜잭션 밖에서 남긴 알림은 바로 보냅니다(`fallbackExecution`).
     */
    @TransactionalEventListener(fallbackExecution = true)
    fun onNotificationSent(event: NotificationSentEvent) {
        val enabled = channels.filter { it.enabled }
        if (enabled.isEmpty()) return
        executor.execute { enabled.forEach { sendWithRetry(it, event.message) } }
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

    private fun sendWithRetry(
        channel: ExternalNotificationChannel,
        message: ExternalMessage,
    ) {
        try {
            retryTemplate.execute<Unit> { channel.send(message) }
        } catch (e: RetryException) {
            log.warn(
                "{} 알림을 {}회 재시도했지만 보내지 못했습니다. 플랫폼 알림만 남습니다. title={}",
                channel.name,
                properties.retry.maxRetries,
                message.title,
                e,
            )
        }
    }

    /** 응답에 담을 실패 원인입니다. webhook URL 같은 비밀값이 섞이지 않게 상태 코드나 예외 종류만 씁니다. */
    private fun failureSummary(e: Exception): String =
        when (e) {
            is RestClientResponseException -> "HTTP ${e.statusCode.value()}"
            else -> e.javaClass.simpleName
        }
}

/** 채널 하나의 발송 결과입니다(NOTI-04 응답). */
data class ChannelResult(
    val channel: String,
    val status: ChannelStatus,
    val detail: String?,
)

enum class ChannelStatus { SENT, FAILED, DISABLED }
