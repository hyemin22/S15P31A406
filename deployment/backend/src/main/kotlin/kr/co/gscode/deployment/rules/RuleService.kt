package kr.co.gscode.deployment.rules

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

@Service
class RuleService(
    private val store: RuleStore,
    private val jsonMapper: JsonMapper,
    private val properties: RuleStorageProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val parser = RuleFileParser()
    private val bundles = linkedMapOf<String, List<RuleResponse>>()
    private var current: String? = null
    private var refreshedAt = Long.MIN_VALUE

    @Synchronized
    fun list(projectType: String): RulesResponse {
        if (projectType !in setOf("frontend", "fullstack")) throw BusinessException(ErrorCode.INVALID_REQUEST)
        val version = currentVersion()
        return RulesResponse(policySetVersion = version, rules = bundle(version).filter { projectType in it.appTypes }.map { it.summary() })
    }

    @Synchronized
    fun get(
        ruleId: String,
        policySetVersion: String?,
    ): RuleResponse {
        if (!ruleId.matches(Regex("G-\\d{2}"))) throw BusinessException(ErrorCode.RULE_NOT_FOUND)
        val version = policySetVersion ?: currentVersion()
        if (!validVersion(version)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
        return bundle(version).firstOrNull { it.ruleId == ruleId } ?: throw BusinessException(ErrorCode.RULE_NOT_FOUND)
    }

    /** 배포 요청 때 현재 버전을 고정해 POLICY_REF로 전달합니다. 저장소 장애 때 임의 버전으로 진행하지 않습니다. */
    @Synchronized
    fun currentVersion(): String =
        storageCall {
            val now = clock.millis()
            current?.takeIf { now - refreshedAt < properties.refreshInterval.toMillis() }?.let { return@storageCall it }
            val pointer = jsonMapper.readValue(checkNotNull(store.read("current.json")), PolicyPointer::class.java)
            check(validVersion(pointer.policySetVersion))
            bundle(pointer.policySetVersion, active = true)
            current = pointer.policySetVersion
            refreshedAt = now
            pointer.policySetVersion
        }

    private fun bundle(
        version: String,
        active: Boolean = false,
    ): List<RuleResponse> =
        storageCall {
            bundles[version]?.let { return@storageCall it }
            val manifestText =
                store.read("policies/$version/manifest.json")
                    ?: throw BusinessException(if (active) ErrorCode.RULE_STORE_UNAVAILABLE else ErrorCode.RULE_VERSION_NOT_FOUND)
            val manifest = jsonMapper.readValue(manifestText, PolicyManifest::class.java)
            check(
                manifest.policySetVersion == version &&
                    manifest.files.size in 1..100 &&
                    manifest.files.distinct().size == manifest.files.size,
            )
            val rules =
                manifest.files
                    .map { file ->
                        check(file.matches(Regex("(common|frontend|backend)/G-\\d{2}\\.md")))
                        val rule = parser.parse(checkNotNull(store.read("policies/$version/$file")), version)
                        check(file.substringAfterLast('/').removeSuffix(".md") == rule.ruleId)
                        rule
                    }.sortedBy { it.ruleId }
            check(rules.map { it.ruleId }.distinct().size == rules.size)
            if (bundles.size >= 16) bundles.remove(bundles.keys.first())
            bundles[version] = rules
            rules
        }

    private fun <T> storageCall(block: () -> T): T =
        try {
            block()
        } catch (e: BusinessException) {
            throw e
        } catch (e: Exception) {
            log.warn("개발 규칙 묶음을 읽지 못했습니다. exception={}", e.javaClass.simpleName)
            throw BusinessException(ErrorCode.RULE_STORE_UNAVAILABLE)
        }

    companion object {
        fun validVersion(version: String): Boolean = version.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) && ".." !in version
    }
}
