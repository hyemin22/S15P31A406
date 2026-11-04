package kr.co.gscode.deployment.rag

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.rag.search.PolicySearcher
import org.springframework.beans.factory.ObjectProvider
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 관리자가 정책 문서 검색 결과와 유사도를 확인합니다(RAG-01). 임계값을 정하고 검색 품질을 평가할 때 씁니다. */
@McpExcluded("관리자가 검색 품질과 임계값을 확인하는 평가·디버그용 API입니다. 현업자의 AI 도구가 부를 일이 없습니다.")
@RestController
@RequestMapping("/api/v1/admin/rag/search")
class AdminRagSearchController(
    private val searchers: ObjectProvider<PolicySearcher>,
) {
    /** RAG-01 정책 문서 검색. RAG가 꺼져 있으면 ERR-RAG-03입니다. */
    @PostMapping
    fun search(
        @Valid @RequestBody request: RagSearchRequest,
    ): ApiResponse<RagSearchResponse> {
        val searcher = searchers.ifAvailable ?: throw BusinessException(ErrorCode.RAG_NOT_READY)
        val threshold = searcher.similarityThreshold
        return ApiResponse(
            RagSearchResponse(
                threshold = threshold,
                hits = searcher.searchUnfiltered(checkNotNull(request.query), request.limit).map { RagSearchHit.of(it, threshold) },
            ),
        )
    }
}
