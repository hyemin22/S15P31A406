package kr.co.gscode.management.notification.dto

/** 테스트 알림(NOTI-04)에서 하나만 골라 보낼 채널입니다. Teams·Outlook 값은 외부 채널 이름(`ExternalNotificationChannel.name`)과 같습니다. */
enum class TestChannel { PLATFORM, TEAMS, OUTLOOK }
