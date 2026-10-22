package kr.co.gscode.management.notification.repository

import kr.co.gscode.management.notification.domain.Notification
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.OffsetDateTime

interface NotificationRepository : JpaRepository<Notification, Long> {
    fun findByRecipientId(
        recipientId: Long,
        pageable: Pageable,
    ): Page<Notification>

    fun findByRecipientIdAndCheckedAtIsNull(
        recipientId: Long,
        pageable: Pageable,
    ): Page<Notification>

    fun countByRecipientIdAndCheckedAtIsNull(recipientId: Long): Long

    fun findByIdAndRecipientId(
        id: Long,
        recipientId: Long,
    ): Notification?

    /** 읽지 않은 내 알림을 한 번에 읽음으로 바꿉니다. 바꾼 행 수를 돌려줍니다. */
    @Modifying
    @Query("UPDATE Notification n SET n.checkedAt = :at WHERE n.recipient.id = :recipientId AND n.checkedAt IS NULL")
    fun markAllRead(
        recipientId: Long,
        at: OffsetDateTime,
    ): Int
}
