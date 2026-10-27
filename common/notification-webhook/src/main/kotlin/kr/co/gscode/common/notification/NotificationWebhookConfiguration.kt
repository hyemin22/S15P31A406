package kr.co.gscode.common.notification

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskExecutor

/**
 * Teams·Outlook 채널과 발송기를 빈으로 등록합니다. 쓰는 앱이 `@Import(NotificationWebhookConfiguration::class)`로 가져옵니다.
 * 앱은 [NotificationSentEvent]를 발행하기만 하면 커밋 뒤 켜져 있는 채널로 보냅니다. 설정은 [NotificationWebhookProperties]입니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationWebhookProperties::class)
class NotificationWebhookConfiguration {
    @Bean
    fun teamsWorkflowChannel(properties: NotificationWebhookProperties) = TeamsWorkflowChannel(properties)

    @Bean
    fun outlookWorkflowChannel(properties: NotificationWebhookProperties) = OutlookWorkflowChannel(properties)

    @Bean
    fun externalNotificationDispatcher(
        channels: List<ExternalNotificationChannel>,
        @Qualifier(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME) executor: TaskExecutor,
        properties: NotificationWebhookProperties,
    ) = ExternalNotificationDispatcher(channels, executor, properties)
}
