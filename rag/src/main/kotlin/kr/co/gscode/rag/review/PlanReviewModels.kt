package kr.co.gscode.rag.review

import kr.co.gscode.rag.store.PolicyChunk

/** 기능에서 뽑는 보안 관심사입니다. 검색 질의는 `"{label} {사실 문장}"`입니다(ADR 0044 결정 3). */
enum class SecurityTopic(
    val label: String,
) {
    DATA_SOURCE("사용 데이터 출처"),
    PERSONAL_DATA("개인정보 처리"),
    EXTERNAL_TRANSFER("외부 서비스 전송"),
    SECRET("비밀정보 관리"),
    USER_INPUT("사용자 입력 검증"),
    FILE_UPLOAD("파일 업로드"),
    DOWNLOAD_EXPORT("다운로드와 내보내기"),
    ERROR_HANDLING("오류 처리"),
    LOGGING("로그 기록"),
    ACCESS_SCOPE("접근 권한"),
    STORAGE("데이터 저장"),
}

/** 판정은 두 가지입니다. 정책 조각을 근거로 든 판정만 FAIL이 될 수 있습니다([VerdictValidator]). */
enum class Verdict {
    PASS,
    FAIL,
}

/** 기능 하나에서 뽑은 보안 관련 사실입니다. */
data class Concern(
    val topic: SecurityTopic,
    val statement: String,
)

/** LLM이 PLAN.md에서 뽑은 기능입니다. 관심사가 없으면 검색·판정 없이 PASS입니다. */
data class PlanFeature(
    val featureId: String,
    val featureName: String,
    val concerns: List<Concern>,
)

/** 판정 LLM에 넘기는 기능 하나의 사실과 정책 조각입니다. */
data class FeatureEvidence(
    val feature: PlanFeature,
    val chunks: List<PolicyChunk>,
)

/** 판정 LLM의 출력입니다. 플랫폼이 [VerdictValidator]로 검증한 뒤에만 씁니다. */
data class Judgment(
    val featureId: String,
    val verdict: Verdict,
    val finding: String,
    val suggestion: String?,
    val citedChunkIds: List<Long>,
)

data class Citation(
    val chunkId: Long,
    val documentId: String,
    val documentTitle: String,
    val heading: String,
    val source: String,
)

/** 기능별 최종 판정입니다. */
data class FeatureResult(
    val featureId: String,
    val featureName: String,
    val verdict: Verdict,
    val finding: String,
    val suggestion: String?,
    val citations: List<Citation>,
)

/** 검토 결과입니다. [result]는 FAIL이 하나라도 있으면 FAIL, 아니면 PASS입니다. */
data class PlanReviewOutcome(
    val result: Verdict,
    val items: List<FeatureResult>,
) {
    companion object {
        fun of(items: List<FeatureResult>): PlanReviewOutcome =
            PlanReviewOutcome(if (items.any { it.verdict == Verdict.FAIL }) Verdict.FAIL else Verdict.PASS, items)
    }
}
