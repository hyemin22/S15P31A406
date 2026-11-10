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
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus.PROMOTING
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.securityscan.SecurityScanService
import kr.co.gscode.deployment.securityscan.SecurityScanStartedResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@McpExcluded("승인자·관리자 전용 API입니다(APR-01~04, APR-06). 현업자는 부를 수 없고, 본인 요청은 승인할 수 없습니다.")
@RestController
@RequestMapping("/api/v1/approvals")
class ApprovalController(
    private val approvalService: ApprovalService,
    private val securityScanService: SecurityScanService,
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

    /**
     * APR-03 배포 승인. 요청된 데이터 소스 전부를 승인합니다.
     * 반영(공개 주소 전환·데이터 권한, 앱 DB를 쓰면 공개 DB 전환까지)을 비동기로 하므로 202와 상태 PROMOTING을 돌려줍니다.
     * 데이터 설정을 받은 새 pod가 뜬 뒤에 공개 주소를 바꾸고 APPROVED로 끝냅니다. 앱 DB 전환이나 새 버전 기동에 실패하면 PROMOTION_FAILED,
     * 그 밖의 반영(배포 정의 저장소·AWS 장애)에 실패하면 승인 대기(PENDING)로 되돌아갑니다(ADR 0035, S15P31A406-564).
     */
    @PostMapping("/{publishRequestId}/approve")
    fun approve(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ResponseEntity<ApiResponse<ReviewResultResponse>> {
        val result = decide(publishRequestId, ReviewDecision.APPROVE, request)
        return ResponseEntity.status(if (result.data.status == PROMOTING) HttpStatus.ACCEPTED else HttpStatus.OK).body(result)
    }

    /**
     * APR-06 보안 검사 다시 하기(ADR 0047 결정 2). 심사 중인 요청의 Trivy 결과가 없거나(검사 중) `ERROR`일 때 Job을 다시 실행하고 202로 답합니다.
     * 결과는 1~2분 뒤 APR-02로 봅니다.
     */
    @PostMapping("/{publishRequestId}/security-scan")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun rescan(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<SecurityScanStartedResponse> =
        ApiResponse(securityScanService.rescan(currentMemberProvider.currentMemberId(), publishRequestId))

    /** APR-04 보완 요청 */
    @PostMapping("/{publishRequestId}/request-changes")
    fun requestChanges(
        @PathVariable publishRequestId: Long,
        @Valid @RequestBody(required = false) request: ReviewRequest?,
    ): ApiResponse<ReviewResultResponse> = decide(publishRequestId, ReviewDecision.REQUEST_CHANGES, request)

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
        ),
    )
}
