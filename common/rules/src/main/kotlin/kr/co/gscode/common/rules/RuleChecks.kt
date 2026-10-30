package kr.co.gscode.common.rules

/**
 * Jenkins에 들어 있는 검사 구현의 버전(검사 버전, `CHECK_REF`)과 그 검사가 자동으로 확인하는 규칙입니다.
 * 검사 구현은 Jenkins 이미지(infra/jenkins/ci/verify.sh의 case, ci/policies/<버전>.sh)에 있고, 이 목록과 같아야 합니다.
 * 규칙 문장만 바꾼 묶음은 이전 묶음의 검사 버전을 그대로 써서, 새 검사 구현 없이도 배포 검사가 멈추지 않습니다(ADR 0025).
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

    fun supports(checkRef: String): Boolean = checkRef in CHECKED_RULES

    /** [ruleIds] 중 [checkRef]의 검사가 자동으로 확인하는 규칙을 ID 순서로 돌려줍니다. 모르는 검사 버전이면 비어 있습니다. */
    fun checkedRuleIds(
        checkRef: String,
        ruleIds: Collection<String>,
    ): List<String> = ruleIds.filter { it in CHECKED_RULES[checkRef].orEmpty() }.distinct().sorted()
}
