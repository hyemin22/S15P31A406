package kr.co.gscode.deployment.rag

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/** 기획서(PLAN.md) 보안 검토입니다(RAG-05·06, ADR 0044). gscode-plan이 기획서 초안을 쓴 뒤 생성 승인 전에 부릅니다. */
@RestController
@RequestMapping("/api/v1/rag/plan-reviews")
class PlanReviewController(
    private val service: PlanReviewService,
    private val member: CurrentMemberProvider,
) {
    /** RAG-05 기획서 보안 검토 */
    @McpApi(
        name = "review_plan_security",
        apiId = "RAG-05",
        description =
            "기획서 초안(PLAN.md)을 회사 보안 문서 기준으로 기능별 검토합니다. 생성 승인을 묻기 전에 부르고 결과를 주의사항에 합칩니다. " +
                "result가 FAIL이면 create_project가 거절되므로 기능별 suggestion대로 기획을 고친 뒤 다시 부릅니다. " +
                "FAIL이 아니면 reviewId를 create_project의 planReviewId로 넘깁니다. " +
                "llmAvailable이 false면 보안 검토를 받지 못한 것이니 통과로 말하지 않습니다. 최대 60초 걸립니다.",
    )
    @PostMapping
    fun review(
        @Valid @RequestBody request: PlanReviewRequest,
    ): ResponseEntity<ApiResponse<PlanReviewResponse>> {
        val review = service.review(member.currentMemberId(), request)
        return ResponseEntity.created(URI.create("/api/v1/rag/plan-reviews/${review.reviewId}")).body(ApiResponse(review))
    }

    /** RAG-06 기획서 보안 검토 결과 조회 */
    @McpApi(
        name = "get_plan_review",
        apiId = "RAG-06",
        description = "저장된 기획서 보안 검토 결과를 봅니다. 요청한 본인과 관리자만 볼 수 있습니다.",
        readOnly = true,
    )
    @GetMapping("/{reviewId}")
    fun get(
        @PathVariable reviewId: Long,
    ): ApiResponse<PlanReviewResponse> = ApiResponse(service.get(member.currentMemberId(), reviewId))
}

/** 관리자가 정책 문서 검색 결과와 유사도를 확인합니다(RAG-01). 임계값을 정하고 검색 품질을 평가할 때 씁니다. */
@McpExcluded("관리자가 검색 품질과 임계값을 확인하는 평가·디버그용 API입니다. 현업자의 AI 도구가 부를 일이 없습니다.")
@RestController
@RequestMapping("/api/v1/admin/rag/search")
class AdminRagSearchController(
    private val service: PlanReviewService,
) {
    /** RAG-01 정책 문서 검색 */
    @PostMapping
    fun search(
        @Valid @RequestBody request: RagSearchRequest,
    ): ApiResponse<RagSearchResponse> = ApiResponse(service.search(request))
}
