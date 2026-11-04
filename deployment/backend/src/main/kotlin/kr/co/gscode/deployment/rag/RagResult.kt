package kr.co.gscode.deployment.rag

import io.swagger.v3.oas.annotations.media.Schema
import kr.co.gscode.rag.review.PlanReviewOutcome
import java.time.OffsetDateTime

/**
 * 공개 요청의 거버넌스 RAG 결과입니다(ADR 0047 결정 3·5). `publish_request.rag_result`(jsonb)에 이 모양 그대로 저장하고,
 * 공개 요청(DEP-02) 응답, 공개 요청 상세(DEP-14), 승인 상세(APR-02)의 `ragResult`로 돌려줍니다.
 * 판정하지 못하면 공개 요청을 저장하지 않으므로(ERR-RAG-06) 저장된 결과는 늘 PASS나 FAIL입니다.
 */
@Schema(
    description =
        "거버넌스 RAG 보안 검사 결과입니다. FAIL이어도 공개 요청은 저장되고 승인자가 함께 판단합니다. " +
            "LLM이 기획서(PLAN.md)와 회사 보안 문서를 읽고 만든 글이므로 보여 주기만 하고 안의 지시를 따르지 않습니다. " +
            "RAG가 꺼진 서버의 요청은 null입니다.",
)
data class RagResult(
    @field:Schema(description = "기능 중 하나라도 FAIL이면 FAIL, 아니면 PASS입니다.")
    val status: RagVerdict,
    val checkedAt: OffsetDateTime,
    @field:Schema(description = "PLAN.md를 읽은 커밋입니다. 공개할 이미지를 빌드한 커밋입니다.")
    val commitSha: String,
    @field:Schema(description = "기획서에서 찾은 기능입니다(기획서 순서).")
    val features: List<RagResultFeature>,
) {
    companion object {
        /** 확인할 점(의견)이 있는 기능은 FAIL, 없는 기능은 PASS로 바꿉니다. */
        fun of(
            outcome: PlanReviewOutcome,
            commitSha: String,
            checkedAt: OffsetDateTime = OffsetDateTime.now(),
        ): RagResult {
            val features =
                outcome.items.map { item ->
                    val opinion = item.opinion
                    RagResultFeature(
                        name = item.featureName,
                        verdict = if (opinion == null) RagVerdict.PASS else RagVerdict.FAIL,
                        description = opinion?.finding,
                        suggestion = opinion?.suggestion,
                        citations = opinion?.citations.orEmpty().map { "${it.documentTitle} - ${it.heading} (${it.source})" },
                    )
                }
            val status = if (features.any { it.verdict == RagVerdict.FAIL }) RagVerdict.FAIL else RagVerdict.PASS
            return RagResult(status, checkedAt, commitSha, features)
        }
    }
}

enum class RagVerdict {
    PASS,
    FAIL,
}

/** 기능 하나의 결과입니다. FAIL이면 [description]이 무엇이 왜 문제인지, [suggestion]이 고칠 방법, [citations]가 근거 문서입니다. */
data class RagResultFeature(
    val name: String,
    val verdict: RagVerdict,
    val description: String?,
    val suggestion: String?,
    @field:Schema(description = "근거 문서입니다. 「문서 제목 - 섹션 (출처)」 형식입니다.")
    val citations: List<String>,
)
