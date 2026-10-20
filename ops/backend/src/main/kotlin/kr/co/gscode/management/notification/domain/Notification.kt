package kr.co.gscode.management.notification.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import kr.co.gscode.management.member.domain.Member
import org.hibernate.annotations.Generated
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/** 플랫폼 내 알림입니다. 운영 관리는 장애·비활성·중지 알림을 남깁니다. 발송 기록일 뿐이고 판정에는 쓰지 않습니다. */
@Entity
@Table(name = "notification")
class Notification(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "recipient_id")
    val recipient: Member,
    @Column(nullable = false)
    val title: String,
    @Column(nullable = false)
    val content: String,
    /** 알림을 눌렀을 때 이동할 운영 관리 화면 안의 경로입니다(예: `/services/12`). */
    val url: String? = null,
    checkedAt: OffsetDateTime? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    var id: Long? = null
        protected set

    /** 수신자가 읽은 일시입니다. 읽기 전에는 비어 있습니다(NOTI-02·03). */
    @Column(name = "checked_at")
    var checkedAt: OffsetDateTime? = checkedAt
        protected set

    /** 발송 일시입니다. DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set

    /** 읽음으로 표시합니다. 이미 읽은 알림은 처음 읽은 시각을 유지합니다. */
    fun markRead(at: OffsetDateTime) {
        if (checkedAt == null) checkedAt = at
    }
}
