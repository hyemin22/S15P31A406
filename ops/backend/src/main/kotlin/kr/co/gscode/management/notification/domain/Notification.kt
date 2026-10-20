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
    /** 알림을 눌렀을 때 이동할 주소입니다. */
    val url: String? = null,
    /** 수신자가 읽은 일시입니다. 읽음 처리는 배포 포털이 하고, 운영 관리는 바꾸지 않습니다. */
    @Column(name = "checked_at")
    val checkedAt: OffsetDateTime? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    var id: Long? = null
        protected set

    /** 발송 일시입니다. DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set
}
