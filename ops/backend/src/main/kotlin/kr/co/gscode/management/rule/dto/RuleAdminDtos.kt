package kr.co.gscode.management.rule.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import kr.co.gscode.common.rules.RuleResponse
import kr.co.gscode.common.rules.RulesResponse
import java.time.OffsetDateTime

/**
 * OPS-14 응답입니다. 지금 적용 중인 묶음, 발행하면 붙을 검사 버전과 자동 검사를 켤 수 있는 규칙, 올린 묶음 목록(최근 발행 순)을 담습니다.
 * 첫 묶음을 발행하기 전(current.json 없음)은 `currentVersion`이 null입니다.
 */
data class RuleOverviewResponse(
    val currentVersion: String?,
    /** Jenkins가 지원하는 마지막 검사 버전입니다. 발행하면 이 검사 버전이 붙습니다. */
    val latestCheckRef: String,
    /** [latestCheckRef]에 검사 구현이 있어 자동 검사를 켤 수 있는 규칙 ID입니다. */
    val checkableRuleIds: List<String>,
    val versions: List<RuleVersionItem>,
)

/** 올린 묶음 하나입니다. Git에서 올린 첫 묶음은 `basedOn`·`publishedBy`가 없습니다. */
data class RuleVersionItem(
    val policySetVersion: String,
    val checkRef: String,
    /** Jenkins가 자동 검사하는 규칙 ID입니다. 나머지 규칙은 AI 안내만 합니다. */
    val autoCheckedRuleIds: List<String>,
    val basedOn: String?,
    val publishedAt: OffsetDateTime?,
    val publishedBy: RulePublisher?,
    val ruleCount: Int,
    val current: Boolean,
)

/** 발행한 관리자입니다. 회원 테이블에 없으면 이름이 null입니다. */
data class RulePublisher(
    val memberId: Long,
    val name: String?,
)

/** OPS-15 응답입니다. 편집기가 초안의 시작점으로 쓰도록 규칙 원문(`source`)을 함께 줍니다. */
data class RuleBundleResponse(
    val policySetVersion: String,
    val checkRef: String,
    val basedOn: String?,
    val publishedAt: OffsetDateTime?,
    val publishedBy: RulePublisher?,
    val current: Boolean,
    val rules: List<RuleFileItem>,
)

/** 묶음 안의 규칙 하나입니다. `autoChecked`가 false면 Jenkins 자동 검사 없이 AI 안내만 합니다. */
data class RuleFileItem(
    val path: String,
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val autoChecked: Boolean,
    val source: String,
)

/**
 * OPS-16·17 요청입니다. 초안 전체(남길 규칙 모두)를 보냅니다. 빠진 규칙은 삭제입니다.
 * 자동 검사는 규칙 파일 머리말의 `auto_check: true`로 켭니다. 검사 버전은 서버가 마지막 검사 버전으로 정합니다.
 */
data class RuleDraftRequest(
    /** 바탕 묶음입니다. 현재 버전이 없는 빈 저장소에서 첫 묶음을 만들 때만 null입니다. */
    val baseVersion: String?,
    @field:NotEmpty
    @field:Valid
    val files: List<RuleDraftFile>,
)

data class RuleDraftFile(
    @field:NotBlank
    val path: String,
    @field:NotBlank
    val source: String,
)

/**
 * OPS-16 응답입니다. AI가 받을 모양 그대로 보여 줍니다.
 * `getRules`는 앱 형태(frontend, fullstack)별 `get_rules` 응답이고, `rules`는 규칙마다의 `get_rule` 응답입니다.
 * `policySetVersion`은 지금 발행하면 붙을 버전입니다. 그 사이 다른 발행이 있으면 바뀔 수 있습니다.
 */
data class RulePreviewResponse(
    val policySetVersion: String,
    val checkRef: String,
    val getRules: Map<String, RulesResponse>,
    val rules: List<RuleResponse>,
    val autoCheckedRuleIds: List<String>,
    val changes: List<RuleChange>,
    /** 바탕 묶음과 자동 검사 여부가 달라진 규칙입니다(지운 규칙은 빼고). 자동 검사만 바꿔도 발행할 수 있습니다. */
    val autoCheckChanges: List<RuleAutoCheckChange>,
    val warnings: List<String>,
)

data class RuleAutoCheckChange(
    val ruleId: String,
    val autoChecked: Boolean,
)

data class RuleChange(
    val ruleId: String,
    val type: RuleChangeType,
)

enum class RuleChangeType { ADDED, MODIFIED, DELETED }

/** OPS-17·18 응답입니다. 지금 적용 중인 묶음과 그 검사 버전입니다. */
data class RuleCurrentResponse(
    val policySetVersion: String,
    val checkRef: String,
)

/** OPS-18 요청입니다. 이미 올린 묶음 중 하나를 고릅니다. */
data class RuleActivateRequest(
    @field:NotBlank
    val policySetVersion: String,
)
