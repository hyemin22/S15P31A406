package kr.co.gscode.common.rules

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RuleFilesTest {
    @Test
    fun `Git 규칙 파일은 모두 형식에 맞는다`() {
        val rules = RuleFiles.validate(TestRuleFiles.git())
        assertEquals(TestRuleFiles.git().size, rules.size)
        assertEquals(rules.map { it.ruleId }.sorted(), rules.map { it.ruleId })
    }

    @Test
    fun `형식이 틀린 파일은 경로와 이유를 붙여 거절한다`() {
        val g01 = TestRuleFiles.git().first { it.path == "common/G-01.md" }
        assertRejected("common/G-01.md: 파일 맨 위에 머리말", g01.copy(source = "# 제목\n"))
        assertRejected("빠진 절", g01.copy(source = g01.source.substringBefore("## 고치는 방법")))
        assertRejected("## 탐지 방법", g01.copy(source = "${g01.source}\n## 탐지 방법\n비공개 검사\n"))
        assertRejected("파일 이름과 id(G-01)가 다릅니다", g01.copy(path = "common/${TestRuleFiles.unusedRuleId()}.md"))
        assertRejected("경로는", g01.copy(path = "secret/G-01.md"))
        assertRejected("KiB", g01.copy(source = g01.source + "가".repeat(RuleFiles.MAX_FILE_BYTES / 3)))
        assertRejected("severity", g01.copy(source = g01.source.replace("severity: BLOCK", "severity: HIGH")))
        assertRejected("version", g01.copy(source = g01.source.replace(Regex("version: \\d+"), "version: 0")))
        assertRejected("app_types", g01.copy(source = g01.source.replace(Regex("app_types: .*"), "app_types: [backend]")))
        val duplicate = TestRuleFiles.git() + g01.copy(path = "frontend/G-01.md")
        assertContains(assertFailsWith<RuleFormatException> { RuleFiles.validate(duplicate) }.message.orEmpty(), "다른 파일에도")
        assertFailsWith<RuleFormatException> { RuleFiles.validate(emptyList()) }
    }

    @Test
    fun `예전 머리말 auto_check는 받기만 하고 응답에 넣지 않는다`() {
        val g01 = TestRuleFiles.git().first { it.path == "common/G-01.md" }
        val legacy = g01.source.replace("auto_fix_allowed: false", "auto_fix_allowed: false\nauto_check: true")
        assertEquals(RuleFileParser().parse(g01.source), RuleFileParser().parse(legacy))
        assertRejected("머리말 키는", g01.copy(source = g01.source.replace("auto_fix_allowed:", "auto_checked: true\nauto_fix_allowed:")))
    }

    private fun assertRejected(
        expected: String,
        file: RuleFile,
    ) {
        val files = TestRuleFiles.git().filterNot { it.path == "common/G-01.md" } + file
        val error = assertFailsWith<RuleFormatException> { RuleFiles.validate(files) }
        assertContains(error.message.orEmpty(), expected)
    }
}
