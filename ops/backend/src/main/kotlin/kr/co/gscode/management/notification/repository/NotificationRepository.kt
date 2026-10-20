package kr.co.gscode.management.notification.repository

import kr.co.gscode.management.notification.domain.Notification
import org.springframework.data.jpa.repository.JpaRepository

interface NotificationRepository : JpaRepository<Notification, Long>
