package kr.co.gscode.management.notification.channel

import kr.co.gscode.common.notification.NotificationWebhookConfiguration
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import

/**
 * Teams·Outlook 발송은 배포 플랫폼과 함께 쓰는 공통 모듈(`common/notification-webhook`)에 있습니다.
 * 운영 관리는 받는 사람과 문구를 정해 [kr.co.gscode.common.notification.NotificationSentEvent]를 발행합니다([kr.co.gscode.management.notification.service.NotificationSender]).
 */
@Configuration(proxyBeanMethods = false)
@Import(NotificationWebhookConfiguration::class)
class NotificationChannelConfig
