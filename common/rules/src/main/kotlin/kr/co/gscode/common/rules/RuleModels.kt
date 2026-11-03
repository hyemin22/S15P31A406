package kr.co.gscode.common.rules

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import java.time.Instant

/** RULE-01·02는 사용자 저장소의 gscode.yaml과 같은 frontend/fullstack 값을 씁니다. */
data class RuleSummary(
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val summary: String,
)

/**
 * [policySetVersion]은 운영 관리의 묶음 버전(ADR 0025)에만 있습니다. CI가 올린 지금 규칙(ADR 0040, `get_rules`·`get_rule`)은 버전이 없어
 * 응답에서 빠집니다. 운영 관리 편집 기능을 지우면(S15P31A406-437) 필드도 지웁니다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RulesResponse(
    val policySetId: String = "gscode",
    val policySetVersion: String? = null,
    val rules: List<RuleSummary>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RuleResponse(
    val policySetId: String = "gscode",
    val policySetVersion: String? = null,
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val summary: String,
    val text: String,
    val examples: Examples,
    val remediation: Remediation,
) {
    data class Examples(
        val valid: String,
        val invalid: String,
    )

    data class Remediation(
        val message: String,
        val autoFixAllowed: Boolean,
    )

    fun summary() = RuleSummary(ruleId, ruleVersion, title, severity, appTypes, summary)
}

/** current.json은 모든 파일 업로드가 끝난 다음 마지막에 바꿉니다. */
data class PolicyPointer(
    val policySetVersion: String,
)

/** 지운 묶음의 표시(`policies/<버전>/deleted.json`)입니다. 운영 관리에서 지운 회원과 시각을 남깁니다. */
data class PolicyTombstone(
    val policySetVersion: String,
    val deletedAt: Instant,
    val deletedBy: Long?,
)

/**
 * 규칙 묶음 하나의 목록(`policies/<버전>/manifest.json`)입니다. 한 번 올리면 바꾸지 않습니다.
 * 운영 관리 이전에 Git에서 올린 묶음에는 [files]와 버전만 있어서, 나머지 필드는 없을 수 있습니다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PolicyManifest(
    val policySetVersion: String,
    val files: List<String>,
    /** Jenkins가 고를 검사 구현의 버전입니다. 없으면 묶음 버전과 같습니다(운영 관리 이전 묶음). */
    val checkRef: String? = null,
    /** [checkRef]의 검사가 자동으로 확인하는 규칙 ID입니다. 나머지 규칙은 AI 안내만 합니다. 없으면 [RuleChecks]로 정합니다. */
    val checkedRuleIds: List<String>? = null,
    /** 운영 관리에서 고쳐 발행했을 때 바탕이 된 묶음 버전입니다. */
    val basedOn: String? = null,
    val publishedAt: Instant? = null,
    /** 발행한 관리자의 회원 ID입니다. Git에서 올린 묶음은 없습니다. */
    val publishedBy: Long? = null,
) {
    fun effectiveCheckRef(): String = checkRef ?: policySetVersion

    fun effectiveCheckedRuleIds(ruleIds: Collection<String>): List<String> =
        checkedRuleIds ?: RuleChecks.checkedRuleIds(effectiveCheckRef(), ruleIds)
}

/** 묶음 안의 규칙 파일 하나입니다. [path]는 `<common|frontend|backend>/G-xx.md`입니다. */
data class RuleFile(
    val path: String,
    val source: String,
)

/** 검증을 마친 규칙 묶음입니다. [rules]는 [files]와 같은 규칙을 ID 순서로 담습니다. */
data class RuleBundle(
    val manifest: PolicyManifest,
    val files: List<RuleFile>,
    val rules: List<RuleResponse>,
)
