package kr.co.gscode.common.rules

import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.time.Instant
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleBundlesTest {
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val store = MemoryRuleStore()
    private val bundles = RuleBundles(store, mapper)
    private val writer = RuleBundleWriter(store, mapper)

    @Test
    fun `Git 규칙 파일은 모두 형식에 맞는다`() {
        val rules = bundles.validate(TestRuleFiles.git(), "policy-v1.0")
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
        assertRejected("KiB", g01.copy(source = g01.source + "가".repeat(RuleBundles.MAX_FILE_BYTES / 3)))
        assertRejected("severity", g01.copy(source = g01.source.replace("severity: BLOCK", "severity: HIGH")))
        assertRejected("version", g01.copy(source = g01.source.replace(Regex("version: \\d+"), "version: 0")))
        assertRejected("app_types", g01.copy(source = g01.source.replace(Regex("app_types: .*"), "app_types: [backend]")))
        val duplicate = TestRuleFiles.git() + g01.copy(path = "frontend/G-01.md")
        assertContains(assertFailsWith<RuleFormatException> { bundles.validate(duplicate, "v") }.message.orEmpty(), "다른 파일에도")
        assertFailsWith<RuleFormatException> { bundles.validate(emptyList(), "v") }
    }

    @Test
    fun `빈 저장소는 현재 버전이 없고 포인터 형식 오류와 저장소 장애는 예외다`() {
        assertNull(bundles.currentVersion())
        assertEquals(emptyList(), store.versionNames())

        store.objects[RuleBundles.CURRENT_KEY] = mapper.writeValueAsString(PolicyPointer("../secret"))
        assertContains(assertFailsWith<IllegalStateException> { bundles.currentVersion() }.message.orEmpty(), "current.json")
        store.objects.remove(RuleBundles.CURRENT_KEY)
        store.unavailable = true
        assertFailsWith<IllegalStateException> { bundles.currentVersion() }
    }

    @Test
    fun `발행하면 파일과 목록을 올린 뒤 현재 버전을 바꾸고 같은 버전은 덮어쓰지 않는다`() {
        writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.0", emptyList(), checkRef = "policy-v1.0"))
        assertEquals("policy-v1.0", bundles.currentVersion())
        val loaded = checkNotNull(bundles.load("policy-v1.0"))
        assertEquals(TestRuleFiles.git().size, loaded.rules.size)
        assertEquals(TestRuleFiles.git().map { it.path }.sorted(), loaded.manifest.files)
        assertEquals(listOf("G-04", "G-05"), loaded.manifest.effectiveCheckedRuleIds(loaded.rules.map { it.ruleId }))

        val changed =
            TestRuleFiles.git().map {
                if (it.path ==
                    "common/G-01.md"
                ) {
                    it.copy(source = it.source.replace("version: 1", "version: 2"))
                } else {
                    it
                }
            }
        writer.publish(changed, PolicyManifest("policy-v1.1", emptyList(), checkRef = "policy-v1.0", basedOn = "policy-v1.0"))
        assertEquals("policy-v1.1", bundles.currentVersion())
        assertEquals(listOf("policy-v1.0", "policy-v1.1"), store.versionNames())

        assertFailsWith<RuleObjectExistsException> {
            writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.1", emptyList(), checkRef = "policy-v1.0"))
        }
        assertEquals(2, checkNotNull(bundles.load("policy-v1.1")).rules.first { it.ruleId == "G-01" }.ruleVersion)

        writer.activate("policy-v1.0")
        assertEquals("policy-v1.0", bundles.currentVersion())
        assertFailsWith<NoSuchElementException> { writer.activate("policy-v9.9") }
    }

    @Test
    fun `지난 묶음을 지우면 삭제 표시만 남기고 현재 버전은 지우지 않는다`() {
        writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.0", emptyList(), checkRef = "policy-v1.0"))
        writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.1", emptyList(), checkRef = "policy-v1.0"))
        val deletedAt = Instant.parse("2026-10-27T03:00:00Z")

        assertFailsWith<RuleVersionInUseException> { writer.delete("policy-v1.1", 1L, deletedAt) }
        writer.delete("policy-v1.0", 1L, deletedAt)

        assertEquals(listOf(RuleBundles.tombstoneKey("policy-v1.0")), store.keys("policies/policy-v1.0/"))
        assertNull(bundles.load("policy-v1.0"))
        assertEquals(listOf("policy-v1.0", "policy-v1.1"), store.versionNames())
        val tombstone = store.objects.getValue(RuleBundles.tombstoneKey("policy-v1.0"))
        assertEquals(1L, mapper.readValue(tombstone, PolicyTombstone::class.java).deletedBy)
        assertFailsWith<NoSuchElementException> { writer.delete("policy-v1.0", 1L, deletedAt) }
        assertFailsWith<NoSuchElementException> { writer.activate("policy-v1.0") }
        assertEquals(TestRuleFiles.git().size, store.keys("policies/policy-v1.1/").size - 1)
    }

    @Test
    fun `지우는 사이 현재 버전이 되면 묶음 목록을 되살리고 거절한다`() {
        writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.0", emptyList(), checkRef = "policy-v1.0"))
        writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v1.1", emptyList(), checkRef = "policy-v1.0"))
        // 다른 관리자가 묶음 목록을 읽은 직후 되돌리기로 이 버전을 현재 버전으로 바꾼 경우
        val racing =
            object : WritableRuleStore by store {
                override fun delete(key: String) {
                    store.delete(key)
                    if (key == RuleBundles.manifestKey("policy-v1.0")) {
                        store.put(RuleBundles.CURRENT_KEY, mapper.writeValueAsBytes(PolicyPointer("policy-v1.0")))
                    }
                }
            }

        assertFailsWith<RuleVersionInUseException> {
            RuleBundleWriter(racing, mapper).delete("policy-v1.0", 1L, Instant.parse("2026-10-27T03:00:00Z"))
        }

        assertEquals(TestRuleFiles.git().size, checkNotNull(bundles.load("policy-v1.0")).rules.size)
        assertNull(store.read(RuleBundles.tombstoneKey("policy-v1.0")))
    }

    @Test
    fun `틀린 묶음이나 지원하지 않는 검사 버전은 아무것도 올리지 않는다`() {
        val broken = TestRuleFiles.git().map { if (it.path == "common/G-01.md") it.copy(source = "broken") else it }
        assertFailsWith<RuleFormatException> { writer.publish(broken, PolicyManifest("policy-v1.0", emptyList())) }
        assertFailsWith<RuleFormatException> { writer.publish(TestRuleFiles.git(), PolicyManifest("policy-v2.0", emptyList())) }
        assertTrue(store.objects.isEmpty())
        assertNull(bundles.load("policy-v1.0"))
    }

    @Test
    fun `운영 관리 이전 묶음은 자기 버전을 검사 버전으로 본다`() {
        val manifest = mapper.readValue("""{"policySetVersion":"policy-v1.0","files":["common/G-01.md"]}""", PolicyManifest::class.java)
        assertEquals("policy-v1.0", manifest.effectiveCheckRef())
        assertEquals(listOf("G-04"), manifest.effectiveCheckedRuleIds(listOf("G-01", "G-04")))
        val written = mapper.writeValueAsString(manifest)
        assertTrue("checkRef" !in written && "publishedAt" !in written, written)
    }

    @Test
    fun `예전 머리말 auto_check는 받기만 하고 응답에 넣지 않는다`() {
        val g01 = TestRuleFiles.git().first { it.path == "common/G-01.md" }
        val legacy = g01.source.replace("auto_fix_allowed: false", "auto_fix_allowed: false\nauto_check: true")
        assertEquals(RuleFileParser().parse(g01.source, "policy-v1.0"), RuleFileParser().parse(legacy, "policy-v1.0"))
        assertRejected("머리말 키는", g01.copy(source = g01.source.replace("auto_fix_allowed:", "auto_checked: true\nauto_fix_allowed:")))
    }

    @Test
    fun `마지막 검사 버전`() {
        assertEquals("policy-v1.1", RuleChecks.latestCheckRef)
    }

    @Test
    fun `검사 버전 목록은 Jenkins verify_sh가 고르는 버전과 같다`() {
        val verify = Files.readString(TestRuleFiles.root.resolve("infra/jenkins/ci/verify.sh"))
        val cases = Regex("^\\s+([a-zA-Z0-9][a-zA-Z0-9._-]*)\\) verifier=", RegexOption.MULTILINE).findAll(verify).map { it.groupValues[1] }
        assertEquals(RuleChecks.checkRefs, cases.toList().sorted())
        RuleChecks.checkRefs.forEach { assertTrue(Files.exists(TestRuleFiles.root.resolve("infra/jenkins/ci/policies/$it.sh")), it) }
    }

    private fun assertRejected(
        expected: String,
        file: RuleFile,
    ) {
        val files = TestRuleFiles.git().filterNot { it.path == "common/G-01.md" } + file
        val error = assertFailsWith<RuleFormatException> { bundles.validate(files, "policy-v1.0") }
        assertContains(error.message.orEmpty(), expected)
    }
}
