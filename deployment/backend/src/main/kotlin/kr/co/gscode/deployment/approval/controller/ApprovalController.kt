package kr.co.gscode.deployment.approval.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.approval.dto.ReviewRequest
import kr.co.gscode.deployment.approval.dto.ReviewResultResponse
import kr.co.gscode.deployment.approval.service.ApprovalService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/approvals/{publishRequestId}")
class ApprovalController(
    private val approvalService: ApprovalService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** APR-03 배포 승인 */
    @PostMapping("/approve")
    fun approve(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.APPROVE, request)

    /** APR-04 보완 요청 */
    @PostMapping("/request-changes")
    fun requestChanges(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.REQUEST_CHANGES, request)

    /** APR-05 반려 */
    @PostMapping("/reject")
    fun reject(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.REJECT, request)

    private fun decide(
        publishRequestId: Long,
        decision: ReviewDecision,
        request: ReviewRequest?,
    ) = ApiResponse(approvalService.decide(currentMemberProvider.currentMemberId(), publishRequestId, decision, request?.reason))
}
