package kr.co.gscode.deployment.approval.dto

import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.dto.PublishRequestResponse.MemberSummary
import kr.co.gscode.deployment.publish.dto.RequestedDataSourceResponse
import java.time.OffsetDateTime

/**
 * 승인(APR-03)·보완 요청(APR-04)·반려(APR-05)의 본문입니다. `reason`은 승인자 의견으로 저장합니다.
 * 보완 요청과 반려는 사유가 반드시 있어야 하고, 승인은 본문 없이 보내도 됩니다.
 * 승인할 때 [excludedDataSourceIds]로 요청된 데이터 소스 일부를 승인하지 않을 수 있고, 그때는 사유가 반드시 있어야 합니다.
 */
data class ReviewRequest(
    @field:Size(max = 2000, message = "2000자 이하여야 합니다.")
    val reason: String? = null,
    /** 승인하지 않을 데이터 소스입니다. 요청된 데이터 소스여야 하고, 승인(APR-03)에서만 받습니다. */
    val excludedDataSourceIds: List<Long> = emptyList(),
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
 * `firstRelease`는 같은 앱에 앞서 승인된 요청이 없는 첫 공개입니다.
 */
data class ApprovalSummaryResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val projectName: String,
    val imageName: String,
    val requester: MemberSummary,
    val firstRelease: Boolean,
    val newDataSourceCount: Int,
    val status: PublishRequestStatus,
    val requestedAt: OffsetDateTime,
    val reviewer: MemberSummary?,
    val reviewerComment: String?,
    val closedAt: OffsetDateTime?,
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
            newDataSourceCount = RequestedDataSourceResponse.of(request, previousApproval).count { it.isNew },
            status = request.status,
            requestedAt = checkNotNull(request.createdAt),
            reviewer = request.reviewer?.let { MemberSummary(it.id, it.name) },
            reviewerComment = request.reviewerComment,
            closedAt = request.closedAt,
        )
    }
}

/**
 * 승인 요청 상세(APR-02)입니다. 승인자는 요청된 데이터 소스 전부와 권한을 보고, 승인할 때 일부를 제외할 수 있습니다.
 * 검사 결과와 AI 코드 검수 결과는 파이프라인 결과 연동(DEP-08) 뒤에 더합니다.
 */
data class ApprovalDetailResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val projectName: String,
    val imageName: String,
    val changeLog: String,
    val requester: MemberSummary,
    val firstRelease: Boolean,
    val dataSources: List<RequestedDataSourceResponse>,
    val status: PublishRequestStatus,
    val requestedAt: OffsetDateTime,
    val reviewer: MemberSummary?,
    val reviewerComment: String?,
    val closedAt: OffsetDateTime?,
    /** 승인되면 공개될 주소입니다. */
    val serviceUrl: String,
    /** 심사 중인 개발 pod의 확인용 주소입니다. */
    val devServiceUrl: String,
) {
    companion object {
        fun of(
            request: PublishRequest,
            previousApproval: PublishRequest?,
            addresses: ServiceAddressProperties,
        ) = ApprovalDetailResponse(
            publishRequestId = checkNotNull(request.id),
            projectId = checkNotNull(request.app.id),
            projectName = request.app.name,
            imageName = request.imageName,
            changeLog = request.changeLog,
            requester = MemberSummary(request.requester.id, request.requester.name),
            firstRelease = previousApproval == null,
            dataSources = RequestedDataSourceResponse.of(request, previousApproval),
            status = request.status,
            requestedAt = checkNotNull(request.createdAt),
            reviewer = request.reviewer?.let { MemberSummary(it.id, it.name) },
            reviewerComment = request.reviewerComment,
            closedAt = request.closedAt,
            serviceUrl = addresses.serviceUrl(request.app.domain),
            devServiceUrl = addresses.devServiceUrl(request.app.domain),
        )
    }
}
