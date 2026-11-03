package kr.co.gscode.common.rules

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/**
 * master에 병합된 Git 규칙(`development-guardrail/policies/`)을 CI가 올려 둔 지금 규칙 한 벌입니다(ADR 0040).
 * 버전을 두지 않고 같은 위치에 덮어씁니다. 이력은 Git이 남깁니다.
 *
 * - `rules/manifest.json`: 파일 목록과 올린 커밋·시각([DeployedRulesManifest]). 파일을 모두 올린 뒤 마지막에 바꿉니다.
 * - `rules/<common|frontend|backend>/G-xx.md`: 규칙 원문
 */
class DeployedRules(
    private val store: RuleStore,
    private val jsonMapper: JsonMapper,
) {
    private val validator = RuleBundles(store, jsonMapper)

    /** 지금 규칙을 읽고 모든 파일을 다시 검증합니다. 아직 올린 적이 없으면(목록 없음) null입니다. */
    fun load(): DeployedRuleSet? {
        val manifest = jsonMapper.readValue(store.read(MANIFEST_KEY) ?: return null, DeployedRulesManifest::class.java)
        val files =
            manifest.files.map { path ->
                check(path.matches(RuleBundles.FILE_PATH)) { "${MANIFEST_KEY}의 파일 경로 형식이 올바르지 않습니다: $path" }
                RuleFile(path, checkNotNull(store.read("$PREFIX$path")) { "목록에 있는 규칙 파일이 없습니다: $path" })
            }
        return DeployedRuleSet(manifest, files, validator.validate(files))
    }

    /** 올릴 파일을 검증하고 규칙을 ID 순서로 돌려줍니다. 틀리면 [RuleFormatException]을 던집니다. */
    fun validate(files: List<RuleFile>): List<RuleResponse> = validator.validate(files)

    /**
     * 규칙 파일을 올리고 목록을 바꾼 뒤, 목록에 없는 이전 파일을 지웁니다. 검증에 실패하면 아무것도 올리지 않습니다.
     * 목록을 마지막에 바꾸므로 읽는 쪽은 올리는 동안에도 이전 목록의 파일을 읽습니다.
     */
    fun upload(
        files: List<RuleFile>,
        commitSha: String?,
        uploadedAt: Instant,
    ): DeployedRulesManifest {
        val writable = store as? WritableRuleStore ?: error("쓰기 가능한 규칙 저장소가 아닙니다.")
        validate(files)
        files.forEach { writable.put("$PREFIX${it.path}", it.source.toByteArray(Charsets.UTF_8)) }
        val manifest = DeployedRulesManifest(files.map { it.path }.sorted(), commitSha?.takeIf { it.isNotBlank() }, uploadedAt)
        writable.put(MANIFEST_KEY, jsonMapper.writeValueAsBytes(manifest))
        val keep = manifest.files.map { "$PREFIX$it" }.toSet() + MANIFEST_KEY
        writable.keys(PREFIX).filterNot { it in keep }.forEach(writable::delete)
        return manifest
    }

    companion object {
        const val PREFIX = "rules/"
        const val MANIFEST_KEY = "${PREFIX}manifest.json"
    }
}

/** 지금 규칙의 목록(`rules/manifest.json`)입니다. [commitSha]는 CI가 올린 플랫폼 저장소의 커밋입니다(로컬에서 올리면 없을 수 있음). */
@JsonIgnoreProperties(ignoreUnknown = true)
data class DeployedRulesManifest(
    val files: List<String>,
    val commitSha: String? = null,
    val uploadedAt: Instant,
)

/** 검증을 마친 지금 규칙입니다. [rules]는 [files]와 같은 규칙을 ID 순서로 담습니다. */
data class DeployedRuleSet(
    val manifest: DeployedRulesManifest,
    val files: List<RuleFile>,
    val rules: List<RuleResponse>,
)
