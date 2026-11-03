package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.DeployedRulesManifest
import kr.co.gscode.common.rules.RuleStore
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** API 통합 테스트는 실제 Git 규칙 파일을 CI가 올린 모양(`rules/`)으로 읽되 S3 통신만 메모리로 바꿉니다. */
class FakeRuleStore : RuleStore {
    val objects = ConcurrentHashMap<String, String>()
    var unavailable = false

    init {
        reset()
    }

    fun reset() {
        objects.clear()
        unavailable = false
        val source = Path.of("../../development-guardrail/policies")
        val files =
            Files.walk(source).use { paths ->
                paths.filter { it.fileName.toString().matches(Regex("G-\\d{2}\\.md")) }.sorted().toList()
            }
        val names = files.map { source.relativize(it).toString().replace('\\', '/') }
        val mapper = JsonMapper.builder().findAndAddModules().build()
        objects[DeployedRules.MANIFEST_KEY] =
            mapper.writeValueAsString(DeployedRulesManifest(names, COMMIT_SHA, Instant.parse("2026-11-03T00:00:00Z")))
        files.zip(names).forEach { (path, name) -> objects["${DeployedRules.PREFIX}$name"] = Files.readString(path) }
    }

    override fun read(key: String): String? {
        check(!unavailable) { "S3 장애" }
        return objects[key]
    }

    companion object {
        const val COMMIT_SHA = "0123456789abcdef0123456789abcdef01234567"
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeRuleConfiguration {
    @Bean
    @Primary
    fun fakeRuleStore() = FakeRuleStore()
}
