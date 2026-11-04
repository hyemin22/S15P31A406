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

/** 기능 하나에서 뽑은 보안 관련 사실입니다. */
data class Concern(
    val topic: SecurityTopic,
    val statement: String,
)

/** LLM이 PLAN.md에서 뽑은 기능입니다. 관심사가 없으면 검색·판정 없이 의견이 없습니다. */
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

/** 판정 LLM의 출력입니다. 의견이 없으면 [opinion]이 null입니다. 플랫폼이 [OpinionValidator]로 검증한 뒤에만 씁니다. */
data class Judgment(
    val featureId: String,
    val opinion: DraftOpinion?,
)

/** 판정 LLM이 낸 의견입니다. [citedChunkIds]는 근거로 든 정책 조각 ID입니다. */
data class DraftOpinion(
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

/**
 * 플랫폼이 검증한 의견입니다. 배포 플랫폼은 의견이 있는 기능을 FAIL로 저장하고, FAIL이어도 공개 여부는 승인자가 정합니다(ADR 0047·0048).
 * [finding]은 무엇이 왜 문제인지, [suggestion]은 고칠 방법, [citations]는 근거 문서입니다.
 */
data class Opinion(
    val finding: String,
    val suggestion: String?,
    val citations: List<Citation>,
)

/** 기능별 검토 결과입니다. 의견이 없으면 [opinion]이 null입니다. */
data class FeatureResult(
    val featureId: String,
    val featureName: String,
    val opinion: Opinion?,
)

/** 검토 결과입니다. 기획서의 기능 순서입니다. */
data class PlanReviewOutcome(
    val items: List<FeatureResult>,
)
