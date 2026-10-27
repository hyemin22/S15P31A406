package kr.co.gscode.deployment.notification.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import kr.co.gscode.deployment.member.domain.Member

/**
 * 플랫폼 내 알림입니다. 배포 플랫폼은 공개 심사 결과 알림을 남기기만 하고,
 * 목록·읽음 처리(NOTI-01~03)는 같은 테이블을 읽는 운영 관리 백엔드가 맡습니다.
 */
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
    /** 알림을 눌렀을 때 이동할 배포 포털 화면 안의 경로입니다(예: `/apps/12`). */
    val url: String?,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    var id: Long? = null
        protected set
}
