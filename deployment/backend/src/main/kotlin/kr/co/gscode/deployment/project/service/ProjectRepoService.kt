package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.gitlab.GitLabBranch
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.dto.BranchResponse
import kr.co.gscode.deployment.project.dto.ProjectRepoResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 프로젝트의 GitLab 저장소를 다룹니다. 저장소는 프로젝트를 만들 때 플랫폼이 만들고(ADR 0018), 다른 저장소를 연결하지 않습니다.
 * 저장소를 옮기려면 프로젝트 이관(PROJ-10)을 씁니다.
 */
@Service
@Transactional(readOnly = true)
class ProjectRepoService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val gitLabClient: GitLabClient,
    private val repositoryProvisioner: RepositoryProvisioner,
) {
    /**
     * REPO-01: 저장소가 없는 프로젝트(저장소를 프로젝트와 함께 만들기 전에 등록한 프로젝트)에 저장소를 만듭니다. 소유자만 할 수 있습니다.
     * 만드는 방법은 프로젝트 등록과 같습니다(Fork, Developer 초대, 기본 브랜치 보호).
     */
    @Transactional
    fun fork(
        memberId: Long,
        projectId: Long,
    ): ProjectRepoResponse {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        checkOwner(app, memberId, allowAdmin = false)
        if (app.repoUrl != null) throw BusinessException(ErrorCode.REPO_ALREADY_LINKED)
        val fork = repositoryProvisioner.provision(app)
        app.repoUrl = fork.pathWithNamespace
        return ProjectRepoResponse.of(checkNotNull(app.id), fork)
    }

    /** REPO-04: 연결된 저장소의 브랜치를 GitLab에서 바로 읽습니다. 기본 브랜치를 맨 앞에, 나머지는 최근 커밋 순으로 둡니다. */
    fun branches(
        memberId: Long,
        projectId: Long,
    ): List<BranchResponse> {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        checkOwner(app, memberId, allowAdmin = true)
        val repoUrl = app.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        val branches = gitLabClient.listBranches(repoUrl) ?: throw BusinessException(ErrorCode.REPO_NOT_FOUND)
        return branches
            .sortedWith(compareByDescending<GitLabBranch> { it.isDefault }.thenByDescending { it.commit.committedDate })
            .map(BranchResponse::of)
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
