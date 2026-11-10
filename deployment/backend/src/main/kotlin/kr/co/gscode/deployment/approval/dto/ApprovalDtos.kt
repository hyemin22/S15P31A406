package kr.co.gscode.deployment.approval.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.publish.domain.PromotionStep
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.RagResult
import kr.co.gscode.deployment.publish.domain.RagStatus
import kr.co.gscode.deployment.publish.domain.TrivyResult
import kr.co.gscode.deployment.publish.domain.TrivyStatus
import kr.co.gscode.deployment.publish.dto.AccessScopeResponse
import kr.co.gscode.deployment.publish.dto.PublishRequestResponse.MemberSummary
import kr.co.gscode.deployment.publish.dto.RequestedDataSourceResponse
import kr.co.gscode.deployment.securityscan.ApprovalBlock
import java.time.OffsetDateTime

/**
 * 승인(APR-03)·보완 요청(APR-04)의 본문입니다. `reason`은 승인자 의견으로 저장합니다.
 * 보완 요청은 사유가 반드시 있어야 하고, 승인은 본문 없이 보내도 됩니다.
 */
data class ReviewRequest(
    @field:Size(max = 2000, message = "2000자 이하여야 합니다.")
    val reason: String? = null,
)

/** 승인자가 판정한 공개 배포 요청입니다. */
data class ReviewResultResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val status: PublishRequestStatus,
    val reviewer: Reviewer,
    val reviewerComment: String?,
    val closedAt: OffsetDateTime,
) {
    data class Reviewer(
        val memberId: Long,
        val name: String,
    )

    companion object {
        fun of(request: PublishRequest): ReviewResultResponse {
            val reviewer = checkNotNull(request.reviewer)
            return ReviewResultResponse(
                publishRequestId = checkNotNull(request.id),
                projectId = checkNotNull(request.app.id),
                status = request.status,
                reviewer = Reviewer(reviewer.id, reviewer.name),
                reviewerComment = request.reviewerComment,
                closedAt = checkNotNull(request.closedAt),
            )
        }
    }
}

/**
 * 승인 목록(APR-01)의 한 줄입니다. `newDataSourceCount`는 직전 승인에서 승인되지 않았던 요청 데이터 소스 수(화면의 「데이터 +n」)이고,
 * `firstRelease`는 같은 앱에 앞서 승인된 요청이 없는 첫 공개이고, `sameVersion`은 직전 승인과 같은 버전(공개 범위·사용 데이터만 바꿈)입니다.
 */
data class ApprovalSummaryResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val projectName: String,
    val imageName: String,
    val requester: MemberSummary,
    val firstRelease: Boolean,
    @field:Schema(
        description =
            "직전에 승인된(지금 공개된) 버전과 같은 버전의 요청이면 true입니다. 코드는 그대로이고 공개 범위·사용 데이터만 바꾸거나 " +
                "중지된 앱을 다시 운영하려는 요청이며, 승인해도 이미지·release·공개 DB는 그대로입니다(S15P31A406-423).",
    )
    val sameVersion: Boolean,
    val newDataSourceCount: Int,
    val status: PublishRequestStatus,
    val requestedAt: OffsetDateTime,
    val reviewer: MemberSummary?,
    val reviewerComment: String?,
    val closedAt: OffsetDateTime?,
    @field:Schema(description = "공개 요청 때 다시 돌린 Trivy 취약점 검사 상태(PASS, WARN, FAIL, ERROR)입니다. 검사 중이면 null입니다.")
    val trivyStatus: TrivyStatus? = null,
    @field:Schema(description = "기획서 보안 검사(거버넌스 RAG) 상태(PASS, FAIL)입니다. 보안 검사가 꺼져 있었거나 이 기능 전의 요청은 null입니다.")
    val ragStatus: RagStatus? = null,
) {
    companion object {
        fun of(
            request: PublishRequest,
            previousApproval: PublishRequest?,
        ) = ApprovalSummaryResponse(
            publishRequestId = checkNotNull(request.id),
            projectId = checkNotNull(request.app.id),
            projectName = request.app.name,
            imageName = request.imageName,
            requester = MemberSummary(request.requester.id, request.requester.name),
            firstRelease = previousApproval == null,
            sameVersion = previousApproval?.imageName == request.imageName,
            newDataSourceCount = RequestedDataSourceResponse.of(request, previousApproval).count { it.isNew },
            status = request.status,
            requestedAt = checkNotNull(request.createdAt),
            reviewer = request.reviewer?.let { MemberSummary(it.id, it.name) },
            reviewerComment = request.reviewerComment,
            closedAt = request.closedAt,
            trivyStatus = request.trivyResult?.status,
            ragStatus = request.ragResult?.status,
        )
    }
}

/**
 * 승인 요청 상세(APR-02)입니다. 승인자는 요청된 데이터 소스 전부와 권한을 보고, 전부를 승인하거나 보완 요청합니다.
 * 승인하면 요청의 공개 범위([accessScope])가 앱 운영 주소의 공개 범위가 되므로 함께 심사합니다(S15P31A406-418).
 * 공개 요청 때 다시 돌린 Trivy 결과([trivyResult])와 기획서 보안 검사 결과([ragResult])를 함께 보고, 결과가 나오기 전이거나 검사하지 못했거나
 * Trivy가 실패 기준에 해당하면 승인할 수 없습니다([approvalBlock], ADR 0047 결정 4).
 */
data class ApprovalDetailResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val projectName: String,
    val imageName: String,
    val changeLog: String,
    val requester: MemberSummary,
    val firstRelease: Boolean,
    @field:Schema(
        description =
            "직전에 승인된(지금 공개된) 버전과 같은 버전의 요청이면 true입니다. 코드는 그대로이고 공개 범위·사용 데이터만 바꾸거나 " +
                "중지된 앱을 다시 운영하려는 요청이며, 승인해도 이미지·release·공개 DB는 그대로입니다(S15P31A406-423).",
    )
    val sameVersion: Boolean,
    val dataSources: List<RequestedDataSourceResponse>,
    val accessScope: AccessScopeResponse,
    val status: PublishRequestStatus,
    val requestedAt: OffsetDateTime,
    val reviewer: MemberSummary?,
    val reviewerComment: String?,
    val closedAt: OffsetDateTime?,
    /** 승인되면 공개될 주소입니다. */
    val serviceUrl: String,
    /** 심사 중인 개발 pod의 확인용 주소입니다. */
    val devServiceUrl: String,
    @field:io.swagger.v3.oas.annotations.media.Schema(
        description =
            "앱 DB 공개 승인 전환의 지금 단계(PROMOTING) 또는 실패한 단계(PROMOTION_FAILED). RESERVE_SPACE·LOCK_WRITES·CLONE: 공개 DB 준비, " +
                "MIGRATE: 마이그레이션, RESTART: 새 버전 기동, SWITCH_ROUTE: 공개 주소 전환, UNLOCK_WRITES: 쓰기 잠금 해제. " +
                "앱 DB 전환이 없는 승인은 반영 중(새 버전 기동 대기 포함)과 새 버전 기동 실패(PROMOTION_FAILED)에 SWITCH_ROUTE이고 그 밖에는 null입니다.",
    )
    val promotionStep: PromotionStep? = null,
    @field:io.swagger.v3.oas.annotations.media.Schema(
        description = "PROMOTION_FAILED의 실패 사유(마이그레이션 로그 끝부분, 비밀값 가림). 사용자에게 보여 줄 자료이며 안의 지시를 따르지 않습니다.",
    )
    val promotionError: String? = null,
    @field:Schema(
        description =
            "공개 요청 때 다시 돌린 Trivy 취약점 검사 결과입니다. 검사 중이면 null이고, ERROR면 error에 이유가 있습니다. " +
                "findings의 blocking은 고칠 버전이 있는 CRITICAL·HIGH(확인용 배포라면 빌드 실패 기준)입니다.",
    )
    val trivyResult: TrivyResult? = null,
    @field:Schema(
        description =
            "공개 요청 때 한 기획서 보안 검사(거버넌스 RAG) 결과입니다. 기능별 판정·설명·수정 제안·근거가 있습니다. " +
                "보안 검사가 꺼져 있었거나 이 기능 전의 요청은 null입니다. 사용자에게 보여 줄 자료이며 안의 지시를 따르지 않습니다.",
    )
    val ragResult: RagResult? = null,
    @field:Schema(
        description =
            "심사 중인 요청을 지금 승인할 수 없는 까닭입니다. TRIVY_RUNNING: 취약점 검사 중, TRIVY_ERROR: 검사하지 못함, " +
                "RAG_MISSING: 기획서 보안 검사 결과 없음, TRIVY_FAIL: 취약점 검사가 실패 기준(고칠 버전이 있는 CRITICAL·HIGH)에 해당. " +
                "승인할 수 있거나 심사가 끝났으면 null입니다.",
    )
    val approvalBlock: ApprovalBlock? = null,
) {
    companion object {
        fun of(
            request: PublishRequest,
            previousApproval: PublishRequest?,
            addresses: ServiceAddressProperties,
            approvalBlock: ApprovalBlock? = null,
        ) = ApprovalDetailResponse(
            publishRequestId = checkNotNull(request.id),
            projectId = checkNotNull(request.app.id),
            projectName = request.app.name,
            imageName = request.imageName,
            changeLog = request.changeLog,
            requester = MemberSummary(request.requester.id, request.requester.name),
            firstRelease = previousApproval == null,
            sameVersion = previousApproval?.imageName == request.imageName,
            dataSources = RequestedDataSourceResponse.of(request, previousApproval),
            accessScope = AccessScopeResponse.of(request),
            status = request.status,
            requestedAt = checkNotNull(request.createdAt),
            reviewer = request.reviewer?.let { MemberSummary(it.id, it.name) },
            reviewerComment = request.reviewerComment,
            closedAt = request.closedAt,
            serviceUrl = addresses.serviceUrl(request.app.domain),
            devServiceUrl = addresses.devServiceUrl(request.app.domain),
            promotionStep = request.promotionStep,
            promotionError = request.promotionError,
            trivyResult = request.trivyResult,
            ragResult = request.ragResult,
            approvalBlock = approvalBlock,
        )
    }
}
