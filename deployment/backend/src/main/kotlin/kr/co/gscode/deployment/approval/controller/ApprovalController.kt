package kr.co.gscode.deployment.approval.controller

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.deployment.approval.dto.ApprovalDetailResponse
import kr.co.gscode.deployment.approval.dto.ApprovalSummaryResponse
import kr.co.gscode.deployment.approval.dto.ReviewRequest
import kr.co.gscode.deployment.approval.dto.ReviewResultResponse
import kr.co.gscode.deployment.approval.service.ApprovalService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/approvals")
class ApprovalController(
    private val approvalService: ApprovalService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** APR-01 승인 목록. `status`는 여러 개를 쉼표로 줄 수 있고, 주지 않으면 승인 대기(PENDING)만 봅니다. */
    @GetMapping
    fun list(
        @RequestParam(required = false) status: Set<PublishRequestStatus>?,
        @RequestParam(required = false) projectId: Long?,
        @RequestParam(required = false) requesterId: Long?,
        @RequestParam(defaultValue = "1") @Min(1, message = "1 이상이어야 합니다.") page: Int,
        @RequestParam(defaultValue = "20") @Min(1, message = "1 이상이어야 합니다.") @Max(100, message = "100 이하여야 합니다.") size: Int,
    ): PageResponse<ApprovalSummaryResponse> =
        approvalService.list(currentMemberProvider.currentMemberId(), status.orEmpty(), projectId, requesterId, page, size)

    /** APR-02 승인 요청 상세 */
    @GetMapping("/{publishRequestId}")
    fun get(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<ApprovalDetailResponse> = ApiResponse(approvalService.get(currentMemberProvider.currentMemberId(), publishRequestId))

    /** APR-03 배포 승인. `excludedDataSourceIds`로 요청된 데이터 소스 일부를 승인하지 않을 수 있습니다(사유 필수). */
    @PostMapping("/{publishRequestId}/approve")
    fun approve(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.APPROVE, request)

    /** APR-04 보완 요청 */
    @PostMapping("/{publishRequestId}/request-changes")
    fun requestChanges(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.REQUEST_CHANGES, request)

    /** APR-05 반려 */
    @PostMapping("/{publishRequestId}/reject")
    fun reject(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.REJECT, request)

    private fun decide(
        publishRequestId: Long,
        decision: ReviewDecision,
        request: ReviewRequest?,
    ) = ApiResponse(
        approvalService.decide(
            currentMemberProvider.currentMemberId(),
            publishRequestId,
            decision,
            request?.reason,
            request?.excludedDataSourceIds.orEmpty(),
        ),
    )
}
