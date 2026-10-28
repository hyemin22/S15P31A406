package kr.co.gscode.deployment.template.service

import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.gitlab.GitLabRepoPath
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.domain.TemplateStatus
import kr.co.gscode.deployment.template.dto.AdminTemplateResponse
import kr.co.gscode.deployment.template.dto.TemplateResponse
import kr.co.gscode.deployment.template.dto.UpdateTemplateRequest
import kr.co.gscode.deployment.template.repository.TemplateRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URI

/** 표준 템플릿을 다룹니다. 목록은 로그인한 누구나 보고(프로젝트 등록의 선택 목록), 관리자 목록과 수정은 관리자만 합니다. */
@Service
@Transactional(readOnly = true)
class TemplateService(
    private val templateRepository: TemplateRepository,
    private val memberRepository: MemberRepository,
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
) {
    /** TMPL-01 템플릿 목록. 지원이 끝난(DEPRECATED) 템플릿은 새 프로젝트에 쓸 수 없으므로 빼고, 등록한 순서로 보여 줍니다. */
    fun listActive(): List<TemplateResponse> =
        templateRepository.findAllByStatusOrderByIdAsc(TemplateStatus.ACTIVE).map(TemplateResponse::of)

    /** TMPL-04 관리자 템플릿 목록. 지원이 끝난 템플릿도 넣어 등록한 순서로 보여 주고, 템플릿마다 앱 타입과 쓰는 앱 수를 붙입니다. */
    fun listForAdmin(memberId: Long): List<AdminTemplateResponse> {
        checkAdmin(memberId)
        val appCounts = templateRepository.countAppsByTemplate().associate { it.templateId to it.appCount }
        return templateRepository.findAllByOrderByIdAsc().map { AdminTemplateResponse.of(it, appCounts[it.id] ?: 0) }
    }

    /**
     * TMPL-05 템플릿 수정. 설명·저장소 주소·상태를 바꿉니다. 이름은 앱 타입 대응의 기준이라 바꿀 수 없습니다.
     * 저장소 주소는 플랫폼 GitLab의 https 프로젝트 주소여야 하고, 프로젝트 등록이 이 저장소를 Fork하므로 바뀌었으면
     * 플랫폼 토큰으로 읽을 수 있는지 GitLab에 확인합니다(ADR 0018). 마지막 지원 중 템플릿은 지원 종료할 수 없습니다(ERR-TMPL-02).
     * 지원을 끝내도 이미 만든 앱은 그대로이고, 새 프로젝트 등록(TMPL-01, PROJ-04)에서만 빠집니다.
     */
    @Transactional
    fun update(
        memberId: Long,
        templateId: Long,
        request: UpdateTemplateRequest,
    ): AdminTemplateResponse {
        checkAdmin(memberId)
        val template = templateRepository.findByIdOrNull(templateId) ?: throw BusinessException(ErrorCode.TEMPLATE_NOT_REGISTERED)
        if (request.name != null && request.name.trim() != template.name) {
            throw invalid("name", "템플릿 이름은 바꿀 수 없습니다. 앱 타입이 이름으로 정해집니다.")
        }
        val repoUrl = checkRepoUrl(template, checkNotNull(request.repoUrl))
        val status = checkNotNull(request.status)
        if (template.isActive && status == TemplateStatus.DEPRECATED) {
            templateRepository.lockForStatusChange()
            if (templateRepository.countByStatus(TemplateStatus.ACTIVE) <= 1) throw BusinessException(ErrorCode.LAST_ACTIVE_TEMPLATE)
        }

        template.update(request.description?.trim()?.ifEmpty { null }, repoUrl, status)
        // 수정 일시는 DB 트리거가 정하므로 저장한 뒤 다시 읽어 응답합니다.
        templateRepository.flush()
        val appCount = templateRepository.countAppsByTemplate().firstOrNull { it.templateId == templateId }?.appCount ?: 0
        return AdminTemplateResponse.of(template, appCount)
    }

    /**
     * 저장소 주소를 `https://{GitLab}/group/project`로 다듬어 돌려줍니다. 지금과 같은 저장소면 GitLab을 부르지 않으므로
     * 설명·상태만 고칠 때는 GitLab 연동이 없어도 됩니다.
     */
    private fun checkRepoUrl(
        template: Template,
        input: String,
    ): String {
        val trimmed = input.trim()
        val host = trimmed.takeIf { it.startsWith(HTTPS) }?.let { runCatching { URI.create(it).host }.getOrNull() }
        val path =
            host?.let { GitLabRepoPath.parse(trimmed, gitLab.host) }
                ?: throw invalid(
                    "repoUrl",
                    "플랫폼 GitLab의 https 프로젝트 주소여야 합니다. 예: https://${gitLab.host ?: "gitlab.example.com"}/group/project",
                )
        val normalized = "$HTTPS$host/$path"
        val currentPath = GitLabRepoPath.parse(template.repoUrl, null)
        if (currentPath.equals(path, ignoreCase = true)) return normalized
        // GitLab은 권한이 없는 비공개 저장소도 없는 저장소처럼 404로 답합니다.
        gitLabClient.findProject(path) ?: throw invalid("repoUrl", "플랫폼 GitLab 계정으로 읽을 수 없는 저장소입니다. 주소와 저장소 권한을 확인해 주세요.")
        return normalized
    }

    private fun checkAdmin(memberId: Long) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    private fun invalid(
        field: String,
        reason: String,
    ) = BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError(field, reason)))

    private companion object {
        const val HTTPS = "https://"
    }
}
