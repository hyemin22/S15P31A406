package kr.co.gscode.deployment.rules

/** policies/README.md의 제한된 머리말과 공개 본문 절만 읽습니다. 탐지 코드는 응답에 섞지 않습니다. */
class RuleFileParser {
    fun parse(
        source: String,
        policySetVersion: String,
    ): RuleResponse {
        val normalized = source.replace("\r\n", "\n")
        require(normalized.startsWith("---\n"))
        val end = normalized.indexOf("\n---\n", 4)
        require(end > 0)
        val pairs =
            normalized.substring(4, end).lines().filter { it.isNotBlank() }.map {
                val parts = it.split(':', limit = 2)
                require(parts.size == 2)
                parts[0].trim() to parts[1].trim()
            }
        val header = pairs.toMap()
        require(header.size == pairs.size && header.keys == HEADER_KEYS)
        val ruleId = header.getValue("id")
        require(ruleId.matches(Regex("G-\\d{2}")))
        val version = header.getValue("version").toInt()
        require(version > 0)
        val severity = header.getValue("severity")
        require(severity in setOf("BLOCK", "WARN", "INFO"))
        val scopes = header.getValue("app_types")
        require(scopes.startsWith('[') && scopes.endsWith(']'))
        val appTypes = scopes.removeSurrounding("[", "]").split(',').map { it.trim() }
        require(appTypes.isNotEmpty() && appTypes.all { it in setOf("frontend", "fullstack") })
        val autoFix = header.getValue("auto_fix_allowed").toBooleanStrict()
        val body = normalized.substring(end + 5)
        val sections = linkedMapOf<String, StringBuilder>()
        var current: StringBuilder? = null
        var fence = false
        body.lines().forEach { line ->
            if (line.trimStart().startsWith("```")) fence = !fence
            if (!fence && line.startsWith("## ")) {
                val name = line.removePrefix("## ").trim()
                require(name in SECTIONS && name !in sections)
                current = StringBuilder().also { sections[name] = it }
            } else {
                require(current != null || line.isBlank())
                current?.appendLine(line)
            }
        }
        require(!fence && sections.keys == SECTIONS)

        fun section(name: String) =
            sections
                .getValue(name)
                .toString()
                .trim()
                .also { require(it.isNotBlank()) }
        return RuleResponse(
            policySetVersion = policySetVersion,
            ruleId = ruleId,
            ruleVersion = version,
            title = header.getValue("title").also { require(it.isNotBlank()) },
            severity = severity,
            appTypes = appTypes.distinct(),
            summary = header.getValue("summary").also { require(it.isNotBlank()) },
            text = "## 규칙\n${section("규칙")}\n\n## 이유\n${section("이유")}",
            examples = RuleResponse.Examples(section("지키는 예시"), section("어기는 예시")),
            remediation = RuleResponse.Remediation(section("고치는 방법"), autoFix),
        )
    }

    private companion object {
        val HEADER_KEYS = setOf("id", "title", "version", "severity", "app_types", "summary", "auto_fix_allowed")
        val SECTIONS = setOf("규칙", "이유", "지키는 예시", "어기는 예시", "고치는 방법")
    }
}
