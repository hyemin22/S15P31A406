package kr.co.gscode.rag.llm

import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.DraftOpinion
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.PlanSecurityLlm
import kr.co.gscode.rag.review.SecurityTopic
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * OpenAI 호환 LLM으로 기획서를 보안 검토합니다(ADR 0046). 호출은 [LlmChat](운영은 [OpenAiChatClient])이 맡고,
 * 이 클래스는 프롬프트([PlanSecurityPrompts])를 만들고 답 JSON을 검토 모델로 바꿉니다.
 *
 * 작은 모델은 JSON을 자주 틀리게 내므로 너그럽게 읽습니다.
 * - 코드 블록 표시나 앞뒤 설명을 걷어내고 처음 `{`부터 마지막 `}`까지만 읽습니다.
 * - 모르는 주제와 빈 문장은 버리고, 추출에서 기능 ID가 없으면 순서대로 `F1`, `F2`를 붙입니다. 판정에서 기능 ID가 없으면 그 판정을 버립니다.
 * - `opinion`이 객체가 아니거나 설명이 비었으면 의견 없음(null)으로 읽습니다.
 * - 글 길이와 개수에 상한을 둡니다.
 * - 최상위에 `features`·`judgments` 배열이 없으면 형식이 틀린 것으로 보고 [LlmCallFailedException]을 던집니다.
 *
 * 의견을 보여 줄지는 플랫폼의 [kr.co.gscode.rag.review.OpinionValidator]가 다시 정합니다.
 */
class OpenAiPlanSecurityLlm(
    private val chat: LlmChat,
    private val json: JsonMapper = JsonMapper.builder().build(),
) : PlanSecurityLlm {
    override fun extract(
        planMarkdown: String,
        projectType: String,
    ): List<PlanFeature> {
        val root = readObject(chat.complete(PlanSecurityPrompts.EXTRACT_SYSTEM, PlanSecurityPrompts.extractUser(planMarkdown, projectType)))
        return root
            .array("features")
            .take(MAX_FEATURES)
            .mapIndexed { index, node ->
                val featureId = node.text("featureId", MAX_ID_LENGTH) ?: "F${index + 1}"
                PlanFeature(
                    featureId = featureId,
                    featureName = node.text("featureName", MAX_NAME_LENGTH) ?: featureId,
                    concerns = node.arrayOrEmpty("concerns").mapNotNull(::toConcern).take(MAX_CONCERNS),
                )
            }
    }

    override fun judge(evidence: List<FeatureEvidence>): List<Judgment> {
        val root = readObject(chat.complete(PlanSecurityPrompts.JUDGE_SYSTEM, PlanSecurityPrompts.judgeUser(evidence)))
        return root.array("judgments").mapNotNull { node ->
            val featureId = node.text("featureId", MAX_ID_LENGTH) ?: return@mapNotNull null
            Judgment(featureId, toOpinion(node.path("opinion")))
        }
    }

    /** `opinion`이 객체이고 설명(`finding`)이 있을 때만 의견입니다. null·빈 설명·다른 모양은 의견 없음입니다. */
    private fun toOpinion(node: JsonNode): DraftOpinion? {
        if (!node.isObject) return null
        val finding = node.text("finding", MAX_FINDING_LENGTH) ?: return null
        return DraftOpinion(
            finding = finding,
            suggestion = node.text("suggestion", MAX_SUGGESTION_LENGTH),
            citedChunkIds = node.arrayOrEmpty("citedChunkIds").mapNotNull(::toChunkId),
        )
    }

    private fun readObject(content: String): JsonNode {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) throw LlmCallFailedException("LLM 답에서 JSON 객체를 찾지 못했습니다.")
        val root =
            try {
                json.readTree(content.substring(start, end + 1))
            } catch (e: JacksonException) {
                throw LlmCallFailedException("LLM 답의 JSON을 읽지 못했습니다: ${e.originalMessage}")
            }
        if (!root.isObject) throw LlmCallFailedException("LLM 답이 JSON 객체가 아닙니다.")
        return root
    }

    private fun toConcern(node: JsonNode): Concern? {
        val code = node.text("topic", MAX_ID_LENGTH) ?: return null
        val topic = SecurityTopic.entries.firstOrNull { it.name.equals(code, ignoreCase = true) || it.label == code } ?: return null
        val statement = node.text("statement", MAX_STATEMENT_LENGTH) ?: return null
        return Concern(topic, statement)
    }

    private fun toChunkId(node: JsonNode): Long? =
        when {
            node.isIntegralNumber -> node.asLong()
            node.isString -> node.asString().trim().toLongOrNull()
            else -> null
        }

    private fun JsonNode.array(name: String): List<JsonNode> {
        val node = path(name)
        if (!node.isArray) throw LlmCallFailedException("LLM 답에 $name 배열이 없습니다.")
        return (0 until node.size()).map(node::get)
    }

    private fun JsonNode.arrayOrEmpty(name: String): List<JsonNode> {
        val node = path(name)
        return if (node.isArray) (0 until node.size()).map(node::get) else emptyList()
    }

    /** 문자열이면 앞뒤 공백을 지우고 [limit]자로 자릅니다. 비었거나 문자열이 아니면 null입니다. */
    private fun JsonNode.text(
        name: String,
        limit: Int,
    ): String? {
        val node = path(name)
        if (!node.isString) return null
        return node
            .asString()
            .trim()
            .take(limit)
            .ifEmpty { null }
    }

    private companion object {
        const val MAX_FEATURES = 50
        const val MAX_CONCERNS = 10
        const val MAX_ID_LENGTH = 50
        const val MAX_NAME_LENGTH = 100
        const val MAX_STATEMENT_LENGTH = 300
        const val MAX_FINDING_LENGTH = 1000
        const val MAX_SUGGESTION_LENGTH = 500
    }
}
