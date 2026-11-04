package kr.co.gscode.deployment.publish.domain

import jakarta.persistence.CascadeType
import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToMany
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.project.domain.App
import org.hibernate.annotations.ColumnTransformer
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/**
 * 공개 배포 요청과 그 심사 결과입니다. API에서는 `publishRequestId`로 부릅니다. 개발 배포의 `deploymentId`(Jenkins 실행 ID)와는 다른 값입니다.
 * 요청은 승인 대기(PENDING)로 시작하고, 승인자가 승인·보완 요청하거나 요청자가 취소하면 끝납니다.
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
    /** 공개 범위: 사내 전체입니다. 부서·사용자 범위와 함께 고를 수 있습니다. 이 칸이 생기기 전 요청은 사내 전체입니다(DB 기본값). */
    @Column(name = "access_company_wide", nullable = false)
    val accessCompanyWide: Boolean = true,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "publish_request_id")
    var id: Long? = null

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var status: PublishRequestStatus = PublishRequestStatus.PENDING

    /** 승인·보완 요청(지난 기록은 반려도)을 처리한 승인자입니다. 처리 전이나 취소된 요청은 비어 있습니다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewer_id")
    var reviewer: Member? = null

    /** 승인자 의견입니다. 보완 요청(지난 반려 포함)은 사유가 반드시 있고, 승인은 비어 있을 수 있습니다. */
    @Column(name = "reviewer_comment")
    var reviewerComment: String? = null

    /** DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null

    @Column(name = "closed_at")
    var closedAt: OffsetDateTime? = null

    /**
     * 공개 후 쓰겠다고 요청한 데이터 소스입니다. 승인자는 전부를 심사해 함께 승인하거나, 하나라도 허용할 수 없으면 보완 요청합니다.
     * 일부만 허용하면 앱이 제대로 동작한다고 기대하기 어려워서 일부만 승인하지 않습니다.
     */
    @OneToMany(mappedBy = "publishRequest", cascade = [CascadeType.ALL], orphanRemoval = true)
    val dataSources: MutableList<PublishRequestDataSource> = mutableListOf()

    /**
     * 앱 DB 전환의 지금 단계(PROMOTING) 또는 실패한 단계(PROMOTION_FAILED)입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절).
     * 앱 DB 전환이 없는 승인은 반영 중(PROMOTING)에만 `SWITCH_ROUTE`이고 끝나면 비웁니다. 앱 DB 전환이 승인(APPROVED)으로 끝나면 마지막 단계가 남습니다.
     */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "promotion_step")
    var promotionStep: PromotionStep? = null
        protected set

    /** 지금 단계에 들어간 일시입니다. 단계별 제한 시간과 중단 복구에 씁니다. */
    @Column(name = "promotion_step_at")
    var promotionStepAt: OffsetDateTime? = null
        protected set

    /** 전환 실패 사유(마이그레이션 로그 끝 100줄 등, 비밀값 가림)입니다. PROMOTION_FAILED일 때만 있습니다. */
    @Column(name = "promotion_error")
    var promotionError: String? = null
        protected set

    /**
     * 공개 범위로 고른 부서(`member.department` 값)입니다. 승인되면 운영 주소를 이 부서 회원에게 엽니다.
     * 앱의 유효 공개 범위는 가장 최근에 승인된 요청의 범위이고, 인증 서버가 운영 주소를 판정할 때 읽습니다(S15P31A406-418).
     */
    @ElementCollection
    @CollectionTable(name = "publish_request_access_department", joinColumns = [JoinColumn(name = "publish_request_id")])
    @Column(name = "department", nullable = false)
    val accessDepartments: MutableSet<String> = mutableSetOf()

    /** 공개 범위로 고른 회원입니다. 승인되면 운영 주소를 이 회원에게 엽니다. */
    @ManyToMany
    @JoinTable(
        name = "publish_request_access_member",
        joinColumns = [JoinColumn(name = "publish_request_id")],
        inverseJoinColumns = [JoinColumn(name = "member_id")],
    )
    val accessMembers: MutableSet<Member> = mutableSetOf()

    /**
     * 공개 요청 때 다시 돌린 Trivy 취약점 검사 결과입니다(ADR 0047 결정 2). 비어 있으면 검사 중이고, 보안 검사 Job이 HOOK-05로 보낸
     * 결과(먼저 온 것)를 남깁니다. 이 결정 전의 요청도 비어 있어 검사 중으로 보이고, 승인자가 다시 검사해 결과를 받습니다.
     */
    @Convert(converter = TrivyResultConverter::class)
    @Column(name = "trivy_result", columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    var trivyResult: TrivyResult? = null
        protected set

    /** 공개 요청 때 거버넌스 RAG가 PLAN.md를 검사한 결과입니다(ADR 0047 결정 3). RAG가 꺼져 있었거나 이 결정 전의 요청은 비어 있습니다. */
    @Convert(converter = RagResultConverter::class)
    @Column(name = "rag_result", columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    var ragResult: RagResult? = null
        protected set

    val requestedDataSources: List<DataSource>
        get() = dataSources.map { it.dataSource }

    fun addDataSource(dataSource: DataSource) {
        dataSources.add(PublishRequestDataSource(this, dataSource))
    }

    fun recordRagResult(result: RagResult) {
        ragResult = result
    }

    /** 검사 결과를 기록합니다. 먼저 온 결과가 남으므로 이미 결과가 있으면 바꾸지 않고 false입니다. */
    fun recordSecurityScan(result: TrivyResult): Boolean {
        if (trivyResult != null) return false
        trivyResult = result
        return true
    }

    /** 검사를 다시 하려고 결과를 비웁니다(검사 중). 결과가 있는지는 호출하는 쪽에서 먼저 확인합니다. */
    fun restartSecurityScan() {
        trivyResult = null
    }

    val isPending: Boolean
        get() = status == PublishRequestStatus.PENDING

    /** 승인자의 판정을 기록하고 요청을 끝냅니다. 승인 대기 상태인지는 호출하는 쪽에서 먼저 확인합니다. */
    fun decide(
        decision: ReviewDecision,
        reviewer: Member,
        comment: String?,
        decidedAt: OffsetDateTime = OffsetDateTime.now(),
    ) {
        check(isPending) { "승인 대기 중인 요청만 판정할 수 있습니다. status=$status" }
        status = decision.resultStatus
        this.reviewer = reviewer
        reviewerComment = comment
        closedAt = decidedAt
    }

    /**
     * 승인입니다. 판정은 승인으로 남기되, 반영을 마칠 때까지 PROMOTING입니다. 승인 대기 상태인지는 호출하는 쪽에서 먼저 확인합니다.
     * 앱 DB를 쓰는 앱은 공개 DB 전환의 첫 단계 `RESERVE_SPACE`부터, 앱 DB 전환이 없는 승인은 공개 주소 전환(`SWITCH_ROUTE`)부터 합니다.
     */
    fun startPromotion(
        reviewer: Member,
        comment: String?,
        decidedAt: OffsetDateTime = OffsetDateTime.now(),
        step: PromotionStep = PromotionStep.RESERVE_SPACE,
    ) {
        check(isPending) { "승인 대기 중인 요청만 승인할 수 있습니다. status=$status" }
        status = PublishRequestStatus.PROMOTING
        this.reviewer = reviewer
        reviewerComment = comment
        closedAt = decidedAt
        promotionStep = step
        promotionStepAt = decidedAt
    }

    /** 전환의 다음 단계로 넘어갑니다. 전환 중이 아니면 아무것도 하지 않고 false입니다. */
    fun movePromotion(
        step: PromotionStep,
        at: OffsetDateTime = OffsetDateTime.now(),
    ): Boolean {
        if (status != PublishRequestStatus.PROMOTING) return false
        if (promotionStep != step) {
            promotionStep = step
            promotionStepAt = at
        }
        return true
    }

    /** 공개 주소를 바꾸고 쓰기 잠금을 푼 뒤 승인으로 끝냅니다. 마지막 단계는 그대로 남깁니다. */
    fun completePromotion() {
        check(status == PublishRequestStatus.PROMOTING) { "전환 중인 요청만 끝낼 수 있습니다. status=$status" }
        status = PublishRequestStatus.APPROVED
    }

    /** 앱 DB 전환이 없는 승인의 반영을 마치고 승인으로 끝냅니다. 전환 단계는 앱 DB 전환에만 남기므로 비웁니다. */
    fun completePublish() {
        check(status == PublishRequestStatus.PROMOTING) { "반영 중인 요청만 끝낼 수 있습니다. status=$status" }
        status = PublishRequestStatus.APPROVED
        promotionStep = null
        promotionStepAt = null
    }

    /** 앱 DB 전환이 없는 승인을 반영하지 못해 승인 대기로 되돌립니다. 판정을 지우므로 승인자가 다시 판정합니다. */
    fun revertPublish() {
        check(status == PublishRequestStatus.PROMOTING) { "반영 중인 요청만 되돌릴 수 있습니다. status=$status" }
        status = PublishRequestStatus.PENDING
        reviewer = null
        reviewerComment = null
        closedAt = null
        promotionStep = null
        promotionStepAt = null
    }

    /** 전환에 실패해 「승인되었으나 전환 실패로 거부됨」으로 끝냅니다. 실패한 단계([promotionStep])와 사유를 남깁니다. */
    fun failPromotion(error: String) {
        check(status == PublishRequestStatus.PROMOTING) { "전환 중인 요청만 실패로 끝낼 수 있습니다. status=$status" }
        status = PublishRequestStatus.PROMOTION_FAILED
        promotionError = error
    }

    /** 요청자가 승인 전에 요청을 거둬들입니다. 사유는 받지 않고, 승인자 칸은 비워 둡니다. 승인 대기 상태인지는 호출하는 쪽에서 먼저 확인합니다. */
    fun cancel(canceledAt: OffsetDateTime = OffsetDateTime.now()) {
        check(isPending) { "승인 대기 중인 요청만 취소할 수 있습니다. status=$status" }
        status = PublishRequestStatus.CANCELED
        closedAt = canceledAt
    }
}

/**
 * 공개 배포 요청의 상태입니다. PENDING과 PROMOTING 말고는 모두 끝난 상태라 다시 바뀌지 않습니다.
 * 반려(REJECTED)는 없앤 판정이라 새로 만들지 않고, 지난 기록을 보여 줄 때만 읽습니다(S15P31A406-289).
 * 승인하면 PROMOTING(승인됨·반영 중)을 거칩니다. 앱 DB를 쓰는 앱은 APPROVED나 PROMOTION_FAILED(승인되었으나 전환 실패로 거부됨)로 끝나고(ADR 0035),
 * 그 밖의 앱은 APPROVED로 끝나거나 반영하지 못하면 PENDING으로 되돌아갑니다([PublishRequest.revertPublish]).
 */
enum class PublishRequestStatus {
    PENDING,
    APPROVED,
    CHANGE_REQUIRED,
    REJECTED,
    CANCELED,
    PROMOTING,
    PROMOTION_FAILED,
    ;

    companion object {
        /** 심사가 끝나지 않은 상태입니다. 이 동안 확인용 배포·새 공개 요청·삭제·이관을 받지 않습니다. */
        val IN_REVIEW: Set<PublishRequestStatus> = setOf(PENDING, PROMOTING)
    }
}

/**
 * 앱 DB를 쓰는 앱의 공개 승인 전환 단계입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절).
 * [SWITCH_ROUTE] 전에 멈추거나 실패하면 실패 처리로, 그 뒤면 해제·정리로 이어 갑니다.
 */
enum class PromotionStep {
    /** 새 공개 DB 몫을 예약합니다(2차 차단). */
    RESERVE_SPACE,

    /** 이전 공개 DB의 쓰기를 잠급니다(읽기는 계속). */
    LOCK_WRITES,

    /** 새 공개 DB를 만들고 이전 공개 DB를 복제합니다. */
    CLONE,

    /** 심사한 release를 새 공개 DB로 커밋하고 PreSync 마이그레이션 Job을 기다립니다. */
    MIGRATE,

    /** 같은 이미지 pod가 공개 계정으로 다시 떠 Healthy가 되기를 기다립니다. */
    RESTART,

    /** 공개 주소를 바꾸고 새 공개 DB를 씁니다. */
    SWITCH_ROUTE,

    /** 이전 공개 DB를 닫고 쓰기 잠금을 풉니다. */
    UNLOCK_WRITES,

    ;

    /** 공개 주소를 바꾸기 전 단계입니다. 멈추면 실패 처리로 끝냅니다. */
    val isBeforeSwitch: Boolean
        get() = ordinal < SWITCH_ROUTE.ordinal
}

/**
 * 승인자의 판정입니다.
 * 승인과 보완 요청 두 가지입니다. 보완 요청은 현업자가 구현 단계부터 다시 진행해 새로 요청합니다.
 */
enum class ReviewDecision(
    val resultStatus: PublishRequestStatus,
    /** 사유(의견)를 반드시 적어야 하는 판정입니다. */
    val requiresReason: Boolean,
) {
    APPROVE(PublishRequestStatus.APPROVED, requiresReason = false),
    REQUEST_CHANGES(PublishRequestStatus.CHANGE_REQUIRED, requiresReason = true),
}
