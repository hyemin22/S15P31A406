package kr.co.gscode.management.rule.dto

import java.time.OffsetDateTime

/**
 * OPS-14 응답입니다. master CI가 S3 `rules/`에 올린 지금 규칙(배포 확인용)을 담습니다(ADR 0040).
 * 아직 올리지 않았으면 `uploaded`가 false이고 나머지는 비어 있습니다.
 */
data class RuleOverviewResponse(
    val uploaded: Boolean,
    /** 올린 플랫폼 저장소 커밋입니다. 로컬에서 커밋 없이 올렸으면 null입니다. */
    val commitSha: String?,
    val uploadedAt: OffsetDateTime?,
    val rules: List<RuleFileItem>,
)

/** 지금 규칙 하나입니다. 원문(`source`)은 규칙 파일 그대로입니다. */
data class RuleFileItem(
    val path: String,
    val ruleId: String,
    val ruleVersion: Int,
    val title: String,
    val severity: String,
    val appTypes: List<String>,
    val source: String,
)
