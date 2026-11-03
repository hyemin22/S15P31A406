package kr.co.gscode.management.rule.service

import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.RuleStore
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.rule.dto.RuleFileItem
import kr.co.gscode.management.rule.dto.RuleOverviewResponse
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.ZoneId

/**
 * 개발 규칙 조회(OPS-14, 기능 명세서 9.5)입니다. master CI가 S3 `rules/`에 올린 지금 규칙을 배포 확인용으로 보여 줍니다(ADR 0040).
 * 규칙은 플랫폼 Git 저장소에서 고치므로 운영 관리는 쓰지 않습니다. 관리자만 부를 수 있습니다.
 */
@Service
class RuleAdminService(
    store: RuleStore,
    jsonMapper: JsonMapper,
    private val currentMemberService: CurrentMemberService,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val rules = DeployedRules(store, jsonMapper)

    /** 아직 올리지 않은 빈 저장소(목록 없음)는 오류가 아니라 `uploaded: false`입니다. 저장소 장애나 틀린 파일은 502 ERR-COMMON-07입니다. */
    fun overview(): RuleOverviewResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        val loaded =
            try {
                rules.load()
            } catch (e: Exception) {
                log.warn("개발 규칙을 읽지 못했습니다. exception={} message={}", e.javaClass.simpleName, e.message)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            } ?: return RuleOverviewResponse(uploaded = false, commitSha = null, uploadedAt = null, rules = emptyList())
        val sources = loaded.files.associate { it.path to it.source }
        return RuleOverviewResponse(
            uploaded = true,
            commitSha = loaded.manifest.commitSha,
            uploadedAt =
                loaded.manifest.uploadedAt
                    .atZone(SEOUL)
                    .toOffsetDateTime(),
            rules =
                loaded.manifest.files
                    .map { path ->
                        val rule = loaded.rules.first { "${it.ruleId}.md" == path.substringAfterLast('/') }
                        RuleFileItem(path, rule.ruleId, rule.ruleVersion, rule.title, rule.severity, rule.appTypes, sources.getValue(path))
                    }.sortedBy { it.ruleId },
        )
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
