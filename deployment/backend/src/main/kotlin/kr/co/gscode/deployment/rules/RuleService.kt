package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.DeployedRuleSet
import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.RuleResponse
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.RuleStore
import kr.co.gscode.common.rules.RulesResponse
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * AI 에이전트가 MCP(`get_rules`·`get_rule`)로 읽는 지금 개발 규칙입니다. master에 병합된 Git 규칙을 CI가 S3 `rules/`에 올립니다(ADR 0040).
 * 규칙은 배포와 상관이 없습니다. 배포 요청은 규칙을 읽지 않고 Jenkins에도 넘기지 않습니다.
 */
@Service
class RuleService(
    store: RuleStore,
    jsonMapper: JsonMapper,
    private val properties: RuleStorageProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reader = DeployedRules(store, jsonMapper)
    private var cached: DeployedRuleSet? = null
    private var refreshedAt = Long.MIN_VALUE

    @Synchronized
    fun list(projectType: String): RulesResponse {
        if (projectType !in setOf("frontend", "fullstack")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        return RulesResponse(rules = current().rules.filter { projectType in it.appTypes }.map { it.summary() })
    }

    @Synchronized
    fun get(ruleId: String): RuleResponse {
        if (!ruleId.matches(Regex("G-\\d{2}"))) throw BusinessException(ErrorCode.RULE_NOT_FOUND)
        return current().rules.firstOrNull { it.ruleId == ruleId } ?: throw BusinessException(ErrorCode.RULE_NOT_FOUND)
    }

    /**
     * 갱신 주기마다 S3에서 다시 읽습니다. CI가 올리는 중이거나 저장소 장애로 읽지 못하면 마지막으로 읽은 규칙을 계속 쓰고,
     * 한 번도 읽지 못했으면 ERR-RULE-03입니다. 아직 올린 적이 없으면(목록 없음) 저장소 장애가 아니라 ERR-RULE-06입니다.
     */
    private fun current(): DeployedRuleSet {
        val now = clock.millis()
        cached?.takeIf { now - refreshedAt < properties.refreshInterval.toMillis() }?.let { return it }
        val loaded =
            try {
                reader.load()
            } catch (e: Exception) {
                log.warn("개발 규칙을 읽지 못했습니다. exception={} message={}", e.javaClass.simpleName, e.message)
                cached?.let { return it }
                throw BusinessException(ErrorCode.RULE_STORE_UNAVAILABLE)
            } ?: throw BusinessException(ErrorCode.RULES_NOT_PUBLISHED)
        cached = loaded
        refreshedAt = now
        return loaded
    }
}
