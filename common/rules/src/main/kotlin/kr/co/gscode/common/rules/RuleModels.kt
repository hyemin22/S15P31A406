package kr.co.gscode.common.rules

/** RULE-01·02는 사용자 저장소의 gscode.yaml과 같은 frontend/fullstack 값을 씁니다. */
data class RuleSummary(
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val summary: String,
)

/** 규칙은 CI가 올린 한 벌뿐이라 버전이 없습니다(ADR 0040). */
data class RulesResponse(
    val policySetId: String = "gscode",
    val rules: List<RuleSummary>,
)

data class RuleResponse(
    val policySetId: String = "gscode",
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

/** 규칙 파일 하나입니다. [path]는 `<common|frontend|backend>/G-xx.md`입니다. */
data class RuleFile(
    val path: String,
    val source: String,
)
