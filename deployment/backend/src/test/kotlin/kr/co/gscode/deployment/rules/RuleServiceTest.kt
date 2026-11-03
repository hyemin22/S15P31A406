package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleServiceTest {
    private val store = FakeRuleStore()
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val service = RuleService(store, mapper, RuleStorageProperties(refreshInterval = Duration.ZERO))

    @Test
    fun `실제 규칙 파일을 앱 형태로 걸러 정렬하고 공개 본문만 버전 없이 반환한다`() {
        val frontend = service.list("frontend")
        val fullstack = service.list("fullstack")
        assertEquals("gscode", frontend.policySetId)
        assertNull(frontend.policySetVersion)
        assertEquals(frontend.rules.map { it.ruleId }.sorted(), frontend.rules.map { it.ruleId })
        assertFalse(frontend.rules.any { it.ruleId in setOf("G-06", "G-10") })
        assertTrue(fullstack.rules.any { it.ruleId == "G-06" })
        val rule = service.get("G-01")
        assertNull(rule.policySetVersion)
        assertTrue(rule.text.contains("## 규칙"))
        assertTrue(rule.examples.valid.isNotBlank())
        assertTrue(rule.remediation.message.isNotBlank())
        val json = mapper.writeValueAsString(rule)
        assertFalse(json.contains("detection"))
        assertFalse(json.contains("policySetVersion"))
    }

    @Test
    fun `CI가 덮어쓴 규칙을 다음 조회부터 돌려준다`() {
        val key = "${DeployedRules.PREFIX}common/G-01.md"
        store.objects.computeIfPresent(key) { _, text -> text.replace(Regex("(?m)^title: .*$"), "title: 바뀐 제목") }
        assertEquals("바뀐 제목", service.get("G-01").title)
    }

    @Test
    fun `읽지 못하면 마지막으로 읽은 규칙을 계속 쓰고 한 번도 읽지 못했으면 저장소 장애로 알린다`() {
        val before = service.get("G-01")
        store.unavailable = true
        assertEquals(before, service.get("G-01"))
        // CI가 올리는 도중 목록에 있는 파일이 잠깐 없어도 이전 규칙을 씁니다.
        store.unavailable = false
        store.objects.remove("${DeployedRules.PREFIX}common/G-01.md")
        assertEquals(before, service.get("G-01"))

        val fresh = RuleService(store, mapper, RuleStorageProperties(refreshInterval = Duration.ZERO))
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { fresh.list("frontend") }
        store.unavailable = true
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { RuleService(store, mapper, RuleStorageProperties()).list("frontend") }
    }

    @Test
    fun `없는 규칙과 잘못된 앱 형태를 빈 목록으로 숨기지 않는다`() {
        assertError(ErrorCode.RULE_NOT_FOUND) { service.get("G-99") }
        assertError(ErrorCode.RULE_NOT_FOUND) { service.get("../secret") }
        assertError(ErrorCode.INVALID_REQUEST) { service.list("FE_BE_DB") }
    }

    @Test
    fun `아직 올린 적 없는 빈 저장소는 저장소 장애와 다른 오류로 알린다`() {
        store.objects.clear()
        assertError(ErrorCode.RULES_NOT_PUBLISHED) { service.list("frontend") }
        assertError(ErrorCode.RULES_NOT_PUBLISHED) { service.get("G-01") }
    }

    @Test
    fun `공개하지 않는 절이 들어간 규칙은 저장소 오류다`() {
        store.objects.computeIfPresent("${DeployedRules.PREFIX}common/G-01.md") { _, text -> "$text\n## 탐지 방법\n비공개 검사\n" }
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { service.list("frontend") }
    }

    private fun assertError(
        code: ErrorCode,
        action: () -> Unit,
    ) {
        assertEquals(code, assertFailsWith<BusinessException>(block = action).errorCode)
    }
}
