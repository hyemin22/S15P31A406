package kr.co.gscode.deployment.notification.repository

import kr.co.gscode.deployment.notification.domain.Notification
import org.springframework.data.jpa.repository.JpaRepository

interface NotificationRepository : JpaRepository<Notification, Long>
