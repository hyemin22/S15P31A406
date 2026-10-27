package kr.co.gscode.deployment.notification.config

import kr.co.gscode.common.notification.NotificationWebhookConfiguration
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import

/**
 * Teams·Outlook 발송은 운영 관리와 함께 쓰는 공통 모듈(`common/notification-webhook`)에 있습니다.
 * 배포 플랫폼은 공개 심사 결과를 [kr.co.gscode.common.notification.NotificationSentEvent]로 발행합니다([kr.co.gscode.deployment.notification.service.ReviewResultNotifier]).
 */
@Configuration(proxyBeanMethods = false)
@Import(NotificationWebhookConfiguration::class)
class NotificationWebhookConfig
