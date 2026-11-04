package kr.co.gscode.deployment.rag

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import kr.co.gscode.rag.store.PolicyChunk

/** RAG-01 관리자 검색 요청입니다. 임계값을 정할 때 쓰므로 임계값 아래 결과도 함께 돌려줍니다. */
data class RagSearchRequest(
    @field:NotBlank(message = "필수 값입니다.")
    val query: String?,
    @field:Min(1, message = "1 이상이어야 합니다.")
    @field:Max(20, message = "20 이하여야 합니다.")
    val limit: Int = 5,
)

data class RagSearchResponse(
    val threshold: Double,
    val hits: List<RagSearchHit>,
)

data class RagSearchHit(
    val chunkId: Long,
    val documentId: String,
    val documentTitle: String,
    val heading: String,
    val content: String,
    val platformHandled: Boolean,
    val score: Double,
    @field:Schema(description = "임계값 이상이라 기획서 검토에 쓰이는 결과인지")
    val aboveThreshold: Boolean,
) {
    companion object {
        fun of(
            chunk: PolicyChunk,
            threshold: Double,
        ) = RagSearchHit(
            chunk.chunkId,
            chunk.documentId,
            chunk.documentTitle,
            chunk.heading,
            chunk.content,
            chunk.platformHandled,
            chunk.score,
            chunk.score >= threshold,
        )
    }
}
