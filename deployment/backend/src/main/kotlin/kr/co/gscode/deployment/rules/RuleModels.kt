package kr.co.gscode.deployment.rules

/** RULE-01·02는 사용자 저장소의 gscode.yaml과 같은 frontend/fullstack 값을 씁니다. */
data class RuleSummary(
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val summary: String,
)

data class RulesResponse(
    val policySetId: String = "gscode",
    val policySetVersion: String,
    val rules: List<RuleSummary>,
)

data class RuleResponse(
    val policySetId: String = "gscode",
    val policySetVersion: String,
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

data class PolicyManifest(
    val policySetVersion: String,
    val files: List<String>,
)

/** S3/SeaweedFS 모두 같은 키 형식으로 읽습니다. null은 객체가 없을 때만 반환합니다. */
interface RuleStore {
    fun read(key: String): String?
}
