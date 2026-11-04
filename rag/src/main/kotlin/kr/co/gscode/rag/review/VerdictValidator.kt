package kr.co.gscode.rag.review

/**
 * 판정 LLM의 출력을 그대로 믿지 않고 규칙을 적용합니다(ADR 0044 결정 4). 이 규칙은 LLM 없이 테스트합니다.
 *
 * | 상황 | 처리 |
 * | --- | --- |
 * | 넘기지 않은 조각을 인용함 | 그 인용을 버림 |
 * | 유효한 인용 없는 FAIL | NEEDS_REVIEW |
 * | "플랫폼이 처리함" 조각만 인용한 FAIL | NEEDS_REVIEW |
 * | 판정에서 빠진 기능 | NEEDS_REVIEW |
 *
 * 같은 기능의 판정이 여러 개면 처음 것만 씁니다. [evidence]에 없는 기능의 판정은 버립니다.
 */
class VerdictValidator {
    fun apply(
        evidence: List<FeatureEvidence>,
        judgments: List<Judgment>,
    ): List<FeatureResult> {
        val byFeature = judgments.groupBy { it.featureId }.mapValues { it.value.first() }
        return evidence.map { item ->
            val feature = item.feature
            val judgment = byFeature[feature.featureId] ?: return@map missing(feature)
            val given = item.chunks.associateBy { it.chunkId }
            val cited = judgment.citedChunkIds.distinct().mapNotNull(given::get)
            val verdict =
                when {
                    judgment.verdict != Verdict.FAIL -> judgment.verdict
                    cited.isEmpty() -> Verdict.NEEDS_REVIEW
                    cited.all { it.platformHandled } -> Verdict.NEEDS_REVIEW
                    else -> Verdict.FAIL
                }
            val finding =
                when {
                    verdict == judgment.verdict -> judgment.finding
                    cited.isEmpty() -> "${judgment.finding} (정책 근거를 확인하지 못해 확인 필요로 바꿨습니다.)"
                    else -> "${judgment.finding} (플랫폼이 대신 처리하는 항목이라 확인 필요로 바꿨습니다.)"
                }
            FeatureResult(
                featureId = feature.featureId,
                featureName = feature.featureName,
                verdict = verdict,
                finding = finding,
                suggestion = judgment.suggestion,
                citations = cited.map { Citation(it.chunkId, it.documentId, it.documentTitle, it.heading, it.source) },
            )
        }
    }

    private fun missing(feature: PlanFeature) =
        FeatureResult(
            featureId = feature.featureId,
            featureName = feature.featureName,
            verdict = Verdict.NEEDS_REVIEW,
            finding = "판정 결과에 이 기능이 빠져 있어 확인이 필요합니다.",
            suggestion = null,
            citations = emptyList(),
        )
}
