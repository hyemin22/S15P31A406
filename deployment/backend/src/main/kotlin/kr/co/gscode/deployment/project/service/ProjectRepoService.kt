package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.gitlab.GitLabBranch
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.gitlab.GitLabRepoPath
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.dto.BranchResponse
import kr.co.gscode.deployment.project.dto.ProjectRepoResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 프로젝트의 GitLab 저장소를 만들거나(Fork) 연결하고, 브랜치를 읽습니다. */
@Service
@Transactional(readOnly = true)
class ProjectRepoService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * REPO-01: 프로젝트 템플릿(`template.repo_url`)의 저장소를 Fork해 앱 저장소를 만듭니다. 소유자만 할 수 있습니다.
     * 저장소 경로는 프로젝트 도메인과 같고, 플랫폼 계정이 만든 저장소라 Owner 권한은 플랫폼에 남습니다.
     */
    @Transactional
    fun fork(
        memberId: Long,
        projectId: Long,
    ): ProjectRepoResponse {
        val app = lockAppWithoutRepo(memberId, projectId, allowAdmin = false)
        val templatePath =
            GitLabRepoPath.parse(app.template.repoUrl, gitLab.host) ?: run {
                log.error("템플릿 저장소 주소가 올바르지 않습니다. templateId={}", app.template.id)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }
        val template = gitLabClient.findProject(templatePath) ?: throw BusinessException(ErrorCode.REPO_NOT_FOUND)
        val fork = gitLabClient.forkProject(template.id, app.domain, app.domain, gitLab.forkNamespace.ifBlank { null })
        app.repoUrl = fork.pathWithNamespace
        return ProjectRepoResponse.of(checkNotNull(app.id), fork)
    }

    /** REPO-02: 이미 있는 GitLab 저장소를 연결합니다. 소유자와 관리자가 할 수 있습니다. */
    @Transactional
    fun link(
        memberId: Long,
        projectId: Long,
        repoUrl: String,
    ): ProjectRepoResponse {
        val app = lockAppWithoutRepo(memberId, projectId, allowAdmin = true)
        val path =
            GitLabRepoPath.parse(repoUrl, gitLab.host)
                ?: throw BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    listOf(ErrorResponse.FieldError("repoUrl", "이 GitLab의 저장소 주소(https://.../group/project) 또는 group/project 형식이어야 합니다.")),
                )
        val project = gitLabClient.findProject(path) ?: throw BusinessException(ErrorCode.REPO_NOT_FOUND)
        app.repoUrl = project.pathWithNamespace
        return ProjectRepoResponse.of(checkNotNull(app.id), project)
    }

    /** REPO-04: 연결된 저장소의 브랜치를 GitLab에서 바로 읽습니다. 기본 브랜치를 맨 앞에, 나머지는 최근 커밋 순으로 둡니다. */
    fun branches(
        memberId: Long,
        projectId: Long,
    ): List<BranchResponse> {
        val app = appRepository.findByIdOrNull(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        checkOwner(app, memberId, allowAdmin = true)
        val repoUrl = app.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        val branches = gitLabClient.listBranches(repoUrl) ?: throw BusinessException(ErrorCode.REPO_NOT_FOUND)
        return branches
            .sortedWith(compareByDescending<GitLabBranch> { it.isDefault }.thenByDescending { it.commit.committedDate })
            .map(BranchResponse::of)
    }

    /** 앱 행을 잠그고 권한과 "아직 저장소가 없음"을 확인합니다. 같은 앱에 동시에 요청해도 저장소는 하나만 생깁니다. */
    private fun lockAppWithoutRepo(
        memberId: Long,
        projectId: Long,
        allowAdmin: Boolean,
    ): App {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        checkOwner(app, memberId, allowAdmin)
        if (app.repoUrl != null) throw BusinessException(ErrorCode.REPO_ALREADY_LINKED)
        return app
    }

    private fun checkOwner(
        app: App,
        memberId: Long,
        allowAdmin: Boolean,
    ) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val isOwner = app.owner.id == member.id
        val isAllowedAdmin = allowAdmin && member.role == MemberRole.ADMIN
        if (!isOwner && !isAllowedAdmin) throw BusinessException(ErrorCode.FORBIDDEN)
    }
}
