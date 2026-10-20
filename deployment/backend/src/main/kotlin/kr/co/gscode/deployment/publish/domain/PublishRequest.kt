package kr.co.gscode.deployment.publish.domain

import jakarta.persistence.CascadeType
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
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.project.domain.App
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/**
 * 공개 배포 요청과 그 심사 결과입니다. API에서는 `publishRequestId`로 부릅니다. 개발 배포의 `deploymentId`(Jenkins 실행 ID)와는 다른 값입니다.
 * 요청은 승인 대기(PENDING)로 시작하고, 승인자가 승인·보완 요청·반려하거나 요청자가 취소하면 끝납니다.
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
    /** 심사할 이미지입니다. 요청할 때 개발 pod에 떠 있던 이미지이고, 승인되면 그 pod를 그대로 운영 pod로 승격합니다. */
    @Column(name = "image_name", nullable = false)
    val imageName: String,
    @Column(name = "change_log", nullable = false)
    val changeLog: String,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "publish_request_id")
    var id: Long? = null

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var status: PublishRequestStatus = PublishRequestStatus.PENDING

    /** 승인·보완 요청·반려를 처리한 승인자입니다. 처리 전이나 취소된 요청은 비어 있습니다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewer_id")
    var reviewer: Member? = null

    /** 승인자 의견입니다. 보완 요청·반려는 사유가 반드시 있고, 승인은 비어 있을 수 있습니다. */
    @Column(name = "reviewer_comment")
    var reviewerComment: String? = null

    /** DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null

    @Column(name = "closed_at")
    var closedAt: OffsetDateTime? = null

    /** 공개 후 쓰겠다고 요청한 데이터 소스입니다. 승인자가 심사하며, 승인할 때 일부를 제외할 수 있습니다. */
    @OneToMany(mappedBy = "publishRequest", cascade = [CascadeType.ALL], orphanRemoval = true)
    val dataSources: MutableList<PublishRequestDataSource> = mutableListOf()

    /** 승인된 데이터 소스입니다. 승인한 요청이면 요청한 것에서 승인자가 제외한 것을 뺀 목록입니다. */
    val approvedDataSources: List<DataSource>
        get() = dataSources.filterNot { it.excluded }.map { it.dataSource }

    fun addDataSource(dataSource: DataSource) {
        dataSources.add(PublishRequestDataSource(this, dataSource))
    }

    val isPending: Boolean
        get() = status == PublishRequestStatus.PENDING

    /**
     * 승인자의 판정을 기록하고 요청을 끝냅니다. 승인 대기 상태인지는 호출하는 쪽에서 먼저 확인합니다.
     * 승인할 때는 [excludedDataSourceIds]의 데이터 소스를 승인하지 않은 것으로 표시합니다. 요청한 데이터 소스인지는 호출하는 쪽에서 먼저 확인합니다.
     */
    fun decide(
        decision: ReviewDecision,
        reviewer: Member,
        comment: String?,
        excludedDataSourceIds: Set<Long> = emptySet(),
        decidedAt: OffsetDateTime = OffsetDateTime.now(),
    ) {
        check(isPending) { "승인 대기 중인 요청만 판정할 수 있습니다. status=$status" }
        check(decision == ReviewDecision.APPROVE || excludedDataSourceIds.isEmpty()) { "데이터 소스는 승인할 때만 제외할 수 있습니다." }
        dataSources.forEach { it.excluded = it.dataSource.id in excludedDataSourceIds }
        status = decision.resultStatus
        this.reviewer = reviewer
        reviewerComment = comment
        closedAt = decidedAt
    }

    /** 요청자가 승인 전에 요청을 거둬들입니다. 사유는 받지 않고, 승인자 칸은 비워 둡니다. 승인 대기 상태인지는 호출하는 쪽에서 먼저 확인합니다. */
    fun cancel(canceledAt: OffsetDateTime = OffsetDateTime.now()) {
        check(isPending) { "승인 대기 중인 요청만 취소할 수 있습니다. status=$status" }
        status = PublishRequestStatus.CANCELED
        closedAt = canceledAt
    }
}

/** 공개 배포 요청의 상태입니다. PENDING 말고는 모두 끝난 상태라 다시 바뀌지 않습니다. */
enum class PublishRequestStatus { PENDING, APPROVED, CHANGE_REQUIRED, REJECTED, CANCELED }

/**
 * 승인자의 판정입니다.
 * 보완 요청은 현업자가 구현 단계부터 다시 진행해 새로 요청하고, 반려는 사유만 남기고 요청을 끝냅니다.
 */
enum class ReviewDecision(
    val resultStatus: PublishRequestStatus,
    /** 사유(의견)를 반드시 적어야 하는 판정입니다. */
    val requiresReason: Boolean,
) {
    APPROVE(PublishRequestStatus.APPROVED, requiresReason = false),
    REQUEST_CHANGES(PublishRequestStatus.CHANGE_REQUIRED, requiresReason = true),
    REJECT(PublishRequestStatus.REJECTED, requiresReason = true),
}
