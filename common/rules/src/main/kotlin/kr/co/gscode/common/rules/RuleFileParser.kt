package kr.co.gscode.common.rules

/** 규칙 파일이나 묶음이 형식에 맞지 않습니다. [reason]은 관리자에게 그대로 보여 줄 수 있는 문장이고, [path]는 문제가 된 파일입니다. */
class RuleFormatException(
    val reason: String,
    val path: String? = null,
) : IllegalArgumentException(if (path == null) reason else "$path: $reason")

/** policies/README.md의 제한된 머리말과 공개 본문 절만 읽습니다. 탐지 코드는 응답에 섞지 않습니다. */
class RuleFileParser {
    fun parse(
        source: String,
        policySetVersion: String? = null,
    ): RuleResponse {
        val normalized = source.replace("\r\n", "\n")
        check(normalized.startsWith("---\n")) { "파일 맨 위에 머리말(---)이 없습니다." }
        val end = normalized.indexOf("\n---\n", 4)
        check(end > 0) { "머리말을 닫는 줄(---)이 없습니다." }
        val pairs =
            normalized.substring(4, end).lines().filter { it.isNotBlank() }.map {
                val parts = it.split(':', limit = 2)
                check(parts.size == 2) { "머리말은 '키: 값' 형식이어야 합니다: $it" }
                parts[0].trim() to parts[1].trim()
            }
        val header = pairs.toMap()
        check(header.size == pairs.size) { "머리말에 같은 키가 두 번 있습니다." }
        check(header.keys - IGNORED_HEADER_KEYS == HEADER_KEYS) { "머리말 키는 ${HEADER_KEYS.joinToString()}만 씁니다." }
        val ruleId = header.getValue("id")
        check(ruleId.matches(RULE_ID)) { "id는 G- 뒤에 두 자리 숫자여야 합니다: $ruleId" }
        val version = header.getValue("version").toIntOrNull()?.takeIf { it > 0 } ?: fail("version은 1 이상의 정수여야 합니다.")
        val severity = header.getValue("severity")
        check(severity in SEVERITIES) { "severity는 ${SEVERITIES.joinToString()} 중 하나여야 합니다." }
        val scopes = header.getValue("app_types")
        check(scopes.startsWith('[') && scopes.endsWith(']')) { "app_types는 [frontend, fullstack] 형식이어야 합니다." }
        val appTypes = scopes.removeSurrounding("[", "]").split(',').map { it.trim() }
        check(appTypes.isNotEmpty() && appTypes.all { it in APP_TYPES }) { "app_types에는 frontend, fullstack만 씁니다." }
        val autoFix = header.getValue("auto_fix_allowed").toBooleanStrictOrNull() ?: fail("auto_fix_allowed는 true 또는 false여야 합니다.")
        val body = normalized.substring(end + 5)
        val sections = linkedMapOf<String, StringBuilder>()
        var current: StringBuilder? = null
        var fence = false
        body.lines().forEach { line ->
            if (line.trimStart().startsWith("```")) fence = !fence
            if (!fence && line.startsWith("## ")) {
                val name = line.removePrefix("## ").trim()
                check(name in SECTIONS) { "본문에는 ${SECTIONS.joinToString { "## $it" }} 절만 씁니다: ## $name" }
                check(name !in sections) { "## $name 절이 두 번 있습니다." }
                current = StringBuilder().also { sections[name] = it }
            } else {
                check(current != null || line.isBlank()) { "머리말 다음에는 ## 규칙 절부터 씁니다." }
                current?.appendLine(line)
            }
        }
        check(!fence) { "닫히지 않은 코드 블록(```)이 있습니다." }
        check(sections.keys == SECTIONS) { "빠진 절이 있습니다: ${(SECTIONS - sections.keys).joinToString { "## $it" }}" }

        fun section(name: String) =
            sections
                .getValue(name)
                .toString()
                .trim()
                .also { check(it.isNotBlank()) { "## $name 절이 비어 있습니다." } }
        return RuleResponse(
            policySetVersion = policySetVersion,
            ruleId = ruleId,
            ruleVersion = version,
            title = header.getValue("title").also { check(it.isNotBlank()) { "title이 비어 있습니다." } },
            severity = severity,
            appTypes = appTypes.distinct(),
            summary = header.getValue("summary").also { check(it.isNotBlank()) { "summary가 비어 있습니다." } },
            text = "## 규칙\n${section("규칙")}\n\n## 이유\n${section("이유")}",
            examples = RuleResponse.Examples(section("지키는 예시"), section("어기는 예시")),
            remediation = RuleResponse.Remediation(section("고치는 방법"), autoFix),
        )
    }

    private inline fun check(
        value: Boolean,
        message: () -> String,
    ) {
        if (!value) fail(message())
    }

    private fun fail(message: String): Nothing = throw RuleFormatException(message)

    companion object {
        val RULE_ID = Regex("G-\\d{2}")
        val HEADER_KEYS = linkedSetOf("id", "title", "version", "severity", "app_types", "summary", "auto_fix_allowed")

        /**
         * 예전에 운영 관리가 규칙별 자동 검사 선택으로 쓰던 키(`auto_check`)입니다. Jenkins는 규칙 설정과 상관없이 모두 검사하므로(S15P31A406-402)
         * 이미 발행된 파일을 읽을 수 있게 받기만 하고 쓰지 않습니다.
         */
        val IGNORED_HEADER_KEYS = setOf("auto_check")
        val SECTIONS = linkedSetOf("규칙", "이유", "지키는 예시", "어기는 예시", "고치는 방법")
        val SEVERITIES = linkedSetOf("BLOCK", "WARN", "INFO")
        val APP_TYPES = linkedSetOf("frontend", "fullstack")
    }
}
