package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.PolicyManifest
import kr.co.gscode.common.rules.PolicyPointer
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuleServiceTest {
    private val store = FakeRuleStore()
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val service = RuleService(store, mapper, RuleStorageProperties(refreshInterval = Duration.ZERO))

    @Test
    fun `실제 규칙 파일을 앱 형태로 걸러 정렬하고 공개 본문만 반환한다`() {
        val frontend = service.list("frontend")
        val fullstack = service.list("fullstack")
        assertEquals("gscode", frontend.policySetId)
        assertEquals("policy-test", frontend.policySetVersion)
        assertEquals(frontend.rules.map { it.ruleId }.sorted(), frontend.rules.map { it.ruleId })
        assertFalse(frontend.rules.any { it.ruleId in setOf("G-06", "G-10") })
        assertTrue(fullstack.rules.any { it.ruleId == "G-06" })
        val rule = service.get("G-01", frontend.policySetVersion)
        assertTrue(rule.text.contains("## 규칙"))
        assertTrue(rule.examples.valid.isNotBlank())
        assertTrue(rule.remediation.message.isNotBlank())
        assertFalse(mapper.writeValueAsString(rule).contains("detection"))
    }

    @Test
    fun `현재 포인터가 바뀌어도 이전에 받은 버전으로 같은 규칙을 읽는다`() {
        val before = service.get("G-01", null)
        store.objects.toMap().filterKeys { it.startsWith("policies/policy-test/") }.forEach { (key, value) ->
            store.objects[key.replace("policy-test", "policy-next")] = value.replace("policy-test", "policy-next")
        }
        store.objects["current.json"] = mapper.writeValueAsString(PolicyPointer("policy-next"))
        assertEquals("policy-next", service.currentVersion())
        assertEquals(before, service.get("G-01", "policy-test"))
    }

    @Test
    fun `검사 버전이 없는 묶음은 자기 버전으로, 운영 관리가 발행한 묶음은 적힌 검사 버전으로 판정한다`() {
        assertEquals(CurrentPolicy("policy-test", "policy-test", emptyList()), service.currentPolicy())
        val files = store.objects.toMap().filterKeys { it.startsWith("policies/policy-test/") && !it.endsWith("manifest.json") }
        files.forEach { (key, value) -> store.objects[key.replace("policy-test", "policy-v1.1")] = value }
        val legacy = mapper.readValue(store.objects.getValue("policies/policy-test/manifest.json"), PolicyManifest::class.java)
        store.objects["policies/policy-v1.1/manifest.json"] =
            mapper.writeValueAsString(
                legacy.copy(
                    policySetVersion = "policy-v1.1",
                    checkRef = "policy-v1.0",
                    checkedRuleIds = listOf("G-04"),
                    basedOn = "policy-test",
                    publishedAt = Instant.parse("2026-10-27T00:00:00Z"),
                    publishedBy = 1,
                ),
            )
        store.objects["current.json"] = mapper.writeValueAsString(PolicyPointer("policy-v1.1"))

        // Jenkins에는 묶음 목록의 checkedRuleIds(관리자가 켠 규칙)만 검사하게 보냅니다.
        assertEquals(CurrentPolicy("policy-v1.1", "policy-v1.0", listOf("G-04")), service.currentPolicy())
        assertEquals("policy-v1.1", service.list("frontend").policySetVersion)
    }

    @Test
    fun `없는 규칙과 버전과 저장소 장애를 구분하고 빈 목록으로 숨기지 않는다`() {
        assertError(ErrorCode.RULE_NOT_FOUND) { service.get("G-99", null) }
        assertError(ErrorCode.RULE_VERSION_NOT_FOUND) { service.get("G-01", "missing") }
        assertError(ErrorCode.RULE_VERSION_NOT_FOUND) { service.get("G-01", "../secret") }
        assertError(ErrorCode.INVALID_REQUEST) { service.list("FE_BE_DB") }
        store.unavailable = true
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { service.list("frontend") }
    }

    @Test
    fun `첫 묶음을 발행하기 전 빈 저장소는 저장소 장애와 다른 오류로 알리고 배포 요청에 쓸 버전도 정하지 않는다`() {
        store.objects.clear()
        assertError(ErrorCode.RULES_NOT_PUBLISHED) { service.list("frontend") }
        assertError(ErrorCode.RULES_NOT_PUBLISHED) { service.get("G-01", null) }
        assertError(ErrorCode.RULES_NOT_PUBLISHED) { service.currentPolicy() }
        // 버전을 지정한 조회는 그 묶음이 없다는 뜻입니다.
        assertError(ErrorCode.RULE_VERSION_NOT_FOUND) { service.get("G-01", "policy-test") }
        store.objects["current.json"] = mapper.writeValueAsString(PolicyPointer("../secret"))
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { service.list("frontend") }
    }

    @Test
    fun `현재 묶음의 파일 누락이나 공개하지 않는 절은 저장소 오류다`() {
        store.objects.remove("policies/policy-test/common/G-01.md")
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { service.list("frontend") }
        store.reset()
        store.objects.computeIfPresent("policies/policy-test/common/G-01.md") { _, text -> "$text\n## 탐지 방법\n비공개 검사\n" }
        assertError(ErrorCode.RULE_STORE_UNAVAILABLE) { service.list("frontend") }
    }

    private fun assertError(
        code: ErrorCode,
        action: () -> Unit,
    ) {
        assertEquals(code, assertFailsWith<BusinessException>(block = action).errorCode)
    }
}
