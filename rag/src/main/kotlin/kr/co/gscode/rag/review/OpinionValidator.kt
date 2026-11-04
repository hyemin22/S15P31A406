package kr.co.gscode.rag.review

/**
 * 판정 LLM의 의견을 그대로 믿지 않고 규칙을 적용합니다(ADR 0044 결정 4, ADR 0048). 이 규칙은 LLM 없이 테스트합니다.
 * 승인자와 사용자에게 보여 줄 의견은 넘긴 정책 조각을 근거로 든 것뿐입니다.
 *
 * | 상황 | 처리 |
 * | --- | --- |
 * | 넘기지 않은 조각을 인용함 | 그 인용을 버림 |
 * | 유효한 인용이 없는 의견 | 의견 없음(null) |
 * | "플랫폼이 처리함" 조각만 인용한 의견 | 의견 없음(null) |
 * | 판정에서 빠진 기능 | 의견 없음(null) |
 *
 * 같은 기능의 판정이 여러 개면 처음 것만 씁니다. [evidence]에 없는 기능의 판정은 버립니다.
 */
class OpinionValidator {
    fun apply(
        evidence: List<FeatureEvidence>,
        judgments: List<Judgment>,
    ): List<FeatureResult> {
        val byFeature = judgments.groupBy { it.featureId }.mapValues { it.value.first() }
        return evidence.map { item ->
            val feature = item.feature
            FeatureResult(feature.featureId, feature.featureName, byFeature[feature.featureId]?.opinion?.let { verify(it, item) })
        }
    }

    private fun verify(
        draft: DraftOpinion,
        evidence: FeatureEvidence,
    ): Opinion? {
        val given = evidence.chunks.associateBy { it.chunkId }
        val cited = draft.citedChunkIds.distinct().mapNotNull(given::get)
        if (cited.isEmpty() || cited.all { it.platformHandled }) return null
        return Opinion(
            finding = draft.finding,
            suggestion = draft.suggestion,
            citations = cited.map { Citation(it.chunkId, it.documentId, it.documentTitle, it.heading, it.source) },
        )
    }
}
