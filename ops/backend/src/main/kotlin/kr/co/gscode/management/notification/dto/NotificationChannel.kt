package kr.co.gscode.management.notification.dto

/**
 * 알림을 보낼 채널입니다. 테스트 알림(NOTI-04)은 하나만 골라 보내고, 관리자 알림(NOTI-05)은 여럿을 고릅니다.
 * Teams·Outlook 값은 외부 채널 이름(`ExternalNotificationChannel.name`)과 같습니다.
 */
enum class NotificationChannel { PLATFORM, TEAMS, OUTLOOK }
