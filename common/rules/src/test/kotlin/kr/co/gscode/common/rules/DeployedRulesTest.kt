package kr.co.gscode.common.rules

import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeployedRulesTest {
    private val store = MemoryRuleStore()
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val rules = DeployedRules(store, mapper)
    private val uploadedAt = Instant.parse("2026-11-03T00:00:00Z")

    @Test
    fun `올린 적이 없으면 null이다`() {
        assertNull(rules.load())
    }

    @Test
    fun `Git 규칙을 버전 없이 rules 아래에 올리고 커밋과 시각을 목록에 남긴다`() {
        val files = TestRuleFiles.git()
        rules.upload(files, "abc123", uploadedAt)

        val loaded = assertNotNullLoad()
        assertEquals(files.map { it.path }.sorted(), loaded.manifest.files)
        assertEquals("abc123", loaded.manifest.commitSha)
        assertEquals(uploadedAt, loaded.manifest.uploadedAt)
        assertEquals(loaded.rules.map { it.ruleId }.sorted(), loaded.rules.map { it.ruleId })
        assertTrue(loaded.rules.all { it.policySetVersion == null })
        assertTrue(store.objects.keys.all { it.startsWith(DeployedRules.PREFIX) })
        assertNull(store.objects["current.json"])
    }

    @Test
    fun `다시 올리면 덮어쓰고 Git에서 지운 규칙 파일은 지운다`() {
        val files = TestRuleFiles.git()
        rules.upload(files, "first", uploadedAt)
        val removed = files.first()
        val changed = files.drop(1).replacing("common/G-02.md") { it.replace(Regex("(?m)^title: .*$"), "title: 새 제목") }
        rules.upload(changed, "second", uploadedAt.plusSeconds(60))

        val loaded = assertNotNullLoad()
        assertEquals("second", loaded.manifest.commitSha)
        assertNull(store.objects["${DeployedRules.PREFIX}${removed.path}"])
        assertTrue(loaded.rules.none { it.ruleId == removed.path.substringAfterLast('/').removeSuffix(".md") })
        assertEquals("새 제목", loaded.rules.first { it.ruleId == "G-02" }.title)
    }

    @Test
    fun `형식이 틀린 파일이 하나라도 있으면 아무것도 올리지 않는다`() {
        rules.upload(TestRuleFiles.git(), "first", uploadedAt)
        val before = store.objects.toMap()
        val broken = TestRuleFiles.git().replacing("common/G-01.md") { it.replace("## 이유", "## 탐지 방법") }
        assertFailsWith<RuleFormatException> { rules.upload(broken, "second", uploadedAt) }
        assertEquals(before, store.objects.toMap())
    }

    @Test
    fun `목록에 있는 파일이 없거나 경로가 틀리면 예외로 알린다`() {
        rules.upload(TestRuleFiles.git(), null, uploadedAt)
        assertNull(assertNotNullLoad().manifest.commitSha)
        store.objects.remove("${DeployedRules.PREFIX}common/G-01.md")
        assertFailsWith<IllegalStateException> { rules.load() }
        store.objects[DeployedRules.MANIFEST_KEY] =
            mapper.writeValueAsString(DeployedRulesManifest(listOf("../secret.md"), null, uploadedAt))
        assertFailsWith<IllegalStateException> { rules.load() }
    }

    private fun assertNotNullLoad(): DeployedRuleSet = checkNotNull(rules.load())

    private fun List<RuleFile>.replacing(
        path: String,
        change: (String) -> String,
    ) = map { if (it.path == path) it.copy(source = change(it.source)) else it }
}
