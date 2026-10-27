package kr.co.gscode.management.publish.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.member.domain.Member
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/**
 * 공개 요청 심사입니다. 운영 관리는 심사 중 여부를 판단할 때 읽기만 합니다.
 * 앱을 중지할 때 진행 중인 심사를 취소(`CANCELED`)로 끝내는 것도 배포 플랫폼에 요청합니다. 반려(`REJECTED`)는 지난 기록에만 있습니다.
 */
@Entity
@Table(name = "publish_request")
class PublishRequest(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "app_id")
    val app: App,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requester_id")
    val requester: Member,
    /** 공개 배포할 이미지입니다. */
    @Column(name = "image_name", nullable = false)
    val imageName: String,
    /** 버전 설명입니다. */
    @Column(name = "change_log", nullable = false)
    val changeLog: String,
    /** 앱마다 `PENDING`인 요청은 하나뿐입니다(`uk_publish_request_app_pending`). */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val status: PublishRequestStatus = PublishRequestStatus.PENDING,
    /** 심사한 승인자입니다. 심사 전에는 비어 있습니다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewer_id")
    val reviewer: Member? = null,
    @Column(name = "reviewer_comment")
    val reviewerComment: String? = null,
    /** 심사를 결정한 일시입니다. */
    @Column(name = "closed_at")
    val closedAt: OffsetDateTime? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "publish_request_id")
    var id: Long? = null
        protected set

    /** 요청 일시입니다. DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set
}

/** 공개 요청 상태입니다. DB 타입 `publish_request_status`와 값이 같아야 합니다. `PENDING`이 심사 중입니다. */
enum class PublishRequestStatus { PENDING, APPROVED, CHANGE_REQUIRED, REJECTED, CANCELED }
