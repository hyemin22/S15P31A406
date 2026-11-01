package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.RuleBundles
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
 * 배포 요청 때 고정하는 규칙 묶음 버전과, Jenkins가 그 묶음을 판정할 검사 버전, 그 검사 중 실제로 켠 규칙입니다.
 * [checkedRuleIds]는 묶음 목록의 checkedRuleIds(관리자가 켠 규칙 ∩ 검사 구현)이고, 없으면(이전 묶음) 검사 버전의 구현 전체입니다.
 */
data class CurrentPolicy(
    val policySetVersion: String,
    val checkRef: String,
    val checkedRuleIds: List<String>,
)

@Service
class RuleService(
    store: RuleStore,
    jsonMapper: JsonMapper,
    private val properties: RuleStorageProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reader = RuleBundles(store, jsonMapper)
    private val bundles = linkedMapOf<String, CachedBundle>()
    private var current: String? = null
    private var refreshedAt = Long.MIN_VALUE

    @Synchronized
    fun list(projectType: String): RulesResponse {
        if (projectType !in setOf("frontend", "fullstack")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        val version = currentVersion()
        return RulesResponse(
            policySetVersion = version,
            rules = bundle(version).rules.filter { projectType in it.appTypes }.map { it.summary() },
        )
    }

    @Synchronized
    fun get(
        ruleId: String,
        policySetVersion: String?,
    ): RuleResponse {
        if (!ruleId.matches(Regex("G-\\d{2}"))) throw BusinessException(ErrorCode.RULE_NOT_FOUND)
        val version = policySetVersion ?: currentVersion()
        if (!RuleBundles.validVersion(version)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
        return bundle(version).rules.firstOrNull { it.ruleId == ruleId } ?: throw BusinessException(ErrorCode.RULE_NOT_FOUND)
    }

    /** 지금 적용 중인 묶음 버전입니다. 첫 묶음을 발행하기 전(current.json 없음)은 저장소 장애가 아니라 ERR-RULE-06입니다. */
    @Synchronized
    fun currentVersion(): String =
        storageCall {
            val now = clock.millis()
            current?.takeIf { now - refreshedAt < properties.refreshInterval.toMillis() }?.let { return@storageCall it }
            val version = reader.currentVersion() ?: throw BusinessException(ErrorCode.RULES_NOT_PUBLISHED)
            bundle(version, active = true)
            current = version
            refreshedAt = now
            version
        }

    /**
     * 배포 요청 때 현재 묶음 버전을 고정해 POLICY_REF로, 그 묶음의 검사 버전을 CHECK_REF로, 켠 규칙을 CHECKED_RULES로 전달합니다.
     * 저장소 장애 때 임의 버전으로 진행하지 않고, 규칙 묶음이 아직 없으면 ERR-RULE-06으로 요청을 받지 않습니다.
     */
    @Synchronized
    fun currentPolicy(): CurrentPolicy {
        val version = currentVersion()
        val bundle = bundle(version)
        return CurrentPolicy(version, bundle.checkRef, bundle.checkedRuleIds)
    }

    private fun bundle(
        version: String,
        active: Boolean = false,
    ): CachedBundle =
        storageCall {
            bundles[version]?.let { return@storageCall it }
            val loaded =
                reader.load(version)
                    ?: throw BusinessException(if (active) ErrorCode.RULE_STORE_UNAVAILABLE else ErrorCode.RULE_VERSION_NOT_FOUND)
            if (bundles.size >= 16) bundles.remove(bundles.keys.first())
            CachedBundle(
                loaded.rules,
                loaded.manifest.effectiveCheckRef(),
                loaded.manifest.effectiveCheckedRuleIds(loaded.rules.map { it.ruleId }),
            ).also { bundles[version] = it }
        }

    private fun <T> storageCall(block: () -> T): T =
        try {
            block()
        } catch (e: BusinessException) {
            throw e
        } catch (e: Exception) {
            log.warn("개발 규칙 묶음을 읽지 못했습니다. exception={} message={}", e.javaClass.simpleName, e.message)
            throw BusinessException(ErrorCode.RULE_STORE_UNAVAILABLE)
        }

    private class CachedBundle(
        val rules: List<RuleResponse>,
        val checkRef: String,
        val checkedRuleIds: List<String>,
    )
}
