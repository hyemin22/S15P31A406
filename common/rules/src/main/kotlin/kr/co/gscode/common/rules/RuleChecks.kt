package kr.co.gscode.common.rules

/**
 * Jenkins에 들어 있는 검사 구현의 버전(검사 버전, `CHECK_REF`)과 그 검사가 자동으로 확인하는 규칙입니다.
 * 검사 구현은 Jenkins 이미지(infra/jenkins/ci/verify.sh의 case, ci/policies/<버전>.sh)에 있고, 이 목록과 같아야 합니다.
 * 운영 관리에서 발행하는 묶음은 늘 마지막 검사 버전([latestCheckRef])을 쓰고, 관리자가 그 버전에 구현이 있는 규칙 중
 * 자동 검사할 규칙을 고릅니다(규칙 파일 머리말 `auto_check`, ADR 0025). 새 검사 버전은 목록 맨 뒤에 더합니다.
 */
object RuleChecks {
    private val CHECKED_RULES =
        mapOf(
            // Verify 단계의 표준 템플릿 구조 검사(G-04)와 Test 단계의 테스트 통과(G-05)
            "policy-v1.0" to setOf("G-04", "G-05"),
            // policy-v1.0에 앱 DB 마이그레이션 정적 검사(G-14, ADR 0035 14)를 더함
            "policy-v1.1" to setOf("G-04", "G-05", "G-14"),
        )

    /** Jenkins가 지원하는 검사 버전입니다. */
    val checkRefs: List<String> get() = CHECKED_RULES.keys.sorted()

    /** 가장 최근에 더한 검사 버전입니다. 운영 관리에서 발행하는 묶음은 이 버전을 씁니다. */
    val latestCheckRef: String get() = CHECKED_RULES.keys.last()

    /** [checkRef]에 검사 구현이 있는 규칙입니다. 모르는 검사 버전이면 비어 있습니다. */
    fun implementedRuleIds(checkRef: String): List<String> = CHECKED_RULES[checkRef].orEmpty().sorted()

    fun supports(checkRef: String): Boolean = checkRef in CHECKED_RULES

    /** [ruleIds] 중 [checkRef]의 검사가 자동으로 확인하는 규칙을 ID 순서로 돌려줍니다. 모르는 검사 버전이면 비어 있습니다. */
    fun checkedRuleIds(
        checkRef: String,
        ruleIds: Collection<String>,
    ): List<String> = ruleIds.filter { it in CHECKED_RULES[checkRef].orEmpty() }.distinct().sorted()
}
