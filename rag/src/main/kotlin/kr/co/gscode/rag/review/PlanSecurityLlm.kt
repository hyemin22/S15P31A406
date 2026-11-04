package kr.co.gscode.rag.review

/**
 * 기획서 보안 검토에 쓰는 LLM입니다(ADR 0044 결정 4). 모델·프롬프트·호출 방식은 구현이 정합니다.
 * 운영 구현은 OpenAI 호환 API를 부르는 [kr.co.gscode.rag.llm.OpenAiPlanSecurityLlm]입니다(S15P31A406-447, ADR 0048).
 * 검색어는 플랫폼이 만들고(tool calling 없음), 출력은 플랫폼이 [OpinionValidator]로 검증합니다.
 * 부를 수 없거나 실패하면 예외를 던집니다. 플랫폼은 판정하지 못한 것으로 보고 공개 요청을 받지 않습니다(ERR-RAG-06, ADR 0047 결정 3).
 */
interface PlanSecurityLlm {
    /** PLAN.md에서 기능마다 보안 관련 사실(관심사)을 뽑습니다. [projectType]은 템플릿 종류(frontend, fullstack)입니다. */
    fun extract(
        planMarkdown: String,
        projectType: String,
    ): List<PlanFeature>

    /** 기능별 사실과 정책 조각만 근거로 의견을 내거나 내지 않습니다. 근거로 든 조각이 없는 의견은 플랫폼이 버립니다. */
    fun judge(evidence: List<FeatureEvidence>): List<Judgment>
}

/** LLM이 연결되지 않았을 때(모델 이름을 설정하지 않음)의 기본 구현입니다. 항상 [PlanSecurityLlmUnavailableException]을 던집니다. */
class UnavailablePlanSecurityLlm : PlanSecurityLlm {
    override fun extract(
        planMarkdown: String,
        projectType: String,
    ): List<PlanFeature> = throw PlanSecurityLlmUnavailableException()

    override fun judge(evidence: List<FeatureEvidence>): List<Judgment> = throw PlanSecurityLlmUnavailableException()
}

class PlanSecurityLlmUnavailableException : RuntimeException("판정 LLM이 연결되지 않았습니다.")

/** LLM이 없거나 실패·시간 초과로 판정하지 못했습니다. [reason]은 사용자에게 보여 줄 수 있는 문장입니다. */
class PlanReviewUnavailableException(
    val reason: String,
    cause: Throwable? = null,
) : RuntimeException(reason, cause)
