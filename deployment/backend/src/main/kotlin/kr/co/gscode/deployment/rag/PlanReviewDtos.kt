package kr.co.gscode.deployment.rag

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import kr.co.gscode.rag.review.FeatureResult
import kr.co.gscode.rag.review.Verdict
import kr.co.gscode.rag.store.PolicyChunk
import java.time.OffsetDateTime

/** RAG-05 기획서 보안 검토 요청입니다. 크기(64KB)는 UTF-8 바이트로 서비스에서 확인합니다. */
data class PlanReviewRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Schema(description = "검토할 PLAN.md 원문(UTF-8 64KB 이하). 플랫폼은 원문을 저장하지 않고 해시만 남깁니다.")
    val planMarkdown: String?,
    @field:NotNull(message = "필수 값입니다.")
    @field:Pattern(regexp = "frontend|fullstack", message = "frontend 또는 fullstack이어야 합니다.")
    @field:Schema(description = "템플릿 종류", allowableValues = ["frontend", "fullstack"])
    val projectType: String?,
)

/** RAG-05·06 응답입니다. [pass]는 [result]가 PASS일 때만 true입니다. 프로젝트 등록(PROJ-04)은 FAIL이 아닌 검토의 [reviewId]를 받습니다. */
data class PlanReviewResponse(
    val reviewId: Long,
    val result: Verdict,
    val pass: Boolean,
    val items: List<PlanReviewItem>,
    @field:Schema(description = "검토에 쓴 정책 문서 ID → 내용 해시")
    val documentVersions: Map<String, String>,
    @field:Schema(description = "판정 LLM을 부를 수 있었는지. false면 기능별 판정 없이 전체가 NEEDS_REVIEW입니다.")
    val llmAvailable: Boolean,
    val createdAt: OffsetDateTime,
)

/** 기능 하나의 판정입니다. LLM 없이 기능을 나누지 못하면 [featureId]가 `plan`(기획서 전체)인 항목 하나만 옵니다. */
data class PlanReviewItem(
    val featureId: String,
    val featureName: String,
    val verdict: Verdict,
    val finding: String,
    val suggestion: String?,
    val citations: List<PlanReviewCitation>,
) {
    companion object {
        fun of(result: FeatureResult) =
            PlanReviewItem(
                featureId = result.featureId,
                featureName = result.featureName,
                verdict = result.verdict,
                finding = result.finding,
                suggestion = result.suggestion,
                citations = result.citations.map { PlanReviewCitation(it.chunkId, it.documentId, it.documentTitle, it.heading, it.source) },
            )
    }
}

/** 판정 근거로 든 정책 조각입니다. */
data class PlanReviewCitation(
    val chunkId: Long,
    val documentId: String,
    val documentTitle: String,
    val heading: String,
    val source: String,
)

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
