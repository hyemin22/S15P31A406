package kr.co.gscode.deployment.approval.dto

import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import java.time.OffsetDateTime

/**
 * 승인(APR-03)·보완 요청(APR-04)·반려(APR-05)의 본문입니다. `reason`은 승인자 의견으로 저장합니다.
 * 보완 요청과 반려는 사유가 반드시 있어야 하고, 승인은 본문 없이 보내도 됩니다.
 */
data class ReviewRequest(
    @field:Size(max = 2000, message = "2000자 이하여야 합니다.")
    val reason: String? = null,
)

/** 승인자가 판정한 결과입니다. `deploymentId`는 공개 배포 요청 ID입니다. */
data class ReviewResultResponse(
    val deploymentId: Long,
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
                deploymentId = checkNotNull(request.id),
                projectId = checkNotNull(request.app.id),
                status = request.status,
                reviewer = Reviewer(reviewer.id, reviewer.name),
                reviewerComment = request.reviewerComment,
                closedAt = checkNotNull(request.closedAt),
            )
        }
    }
}
