package kr.co.gscode.deployment.publish.service

import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProject
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.gitlab.GitLabRepoPath
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.DeployManifestStore
import kr.co.gscode.deployment.manifest.ReleaseManifest
import kr.co.gscode.deployment.manifest.Routing
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.publish.dto.ReleaseCommitsResponse
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * DEP-15 공개 요청의 변경 커밋입니다. 현업자가 변경 내역을 쓸 때 참고하도록, 이전 공개 버전 이후 이번에 공개할 버전까지의 커밋을 GitLab에서 읽습니다.
 *
 * 이미지(digest)는 커밋을 모르므로 배포 기록으로 찾습니다. 배포 정의 저장소의 `routing.yaml`이 개발·공개 주소의 release(배포 ID)를 가리키고,
 * 그 release의 `values.yaml`에 산출물 참조가 있습니다. 이미지와 참조가 같은 release의 Jenkins 빌드 결과(pipeline-result.json)에 빌드한 커밋이 있습니다.
 * 처음 공개하는 앱은 템플릿 저장소의 기본 브랜치와 비교해 Fork 이후 커밋을 봅니다.
 */
@Service
@Transactional(readOnly = true)
class ReleaseCommitService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
    private val jenkinsClient: JenkinsClient,
    private val manifestStore: DeployManifestStore,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 소유자와 관리자가 볼 수 있습니다. 머지 커밋은 머지한 커밋과 내용이 겹치므로 빼고, 최근 커밋부터 [MAX_COMMITS]개까지 줍니다.
     * 확인용 버전이 공개된 버전과 같으면 바뀐 커밋이 없으므로 빈 목록입니다(S15P31A406-423).
     * 확인용 버전이나 이전 공개 버전의 커밋을 찾지 못하면 ERR-DEP-11입니다(배포 정의 저장소 설정이 없거나 Jenkins 빌드 기록 보관 기간이 지난 경우).
     */
    fun commits(
        memberId: Long,
        projectId: Long,
    ): ReleaseCommitsResponse {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        checkOwnerOrAdmin(app, memberId)
        val repoPath = app.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        val imageName = app.developImageName ?: throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        val previousImageName = app.deployImageName
        // 공개된 버전과 같은 버전의 공개 요청(공개 범위·사용 데이터만 바꿈, S15P31A406-423)은 바뀐 커밋이 없습니다.
        if (previousImageName == imageName) {
            return ReleaseCommitsResponse.of(projectId, imageName, previousImageName, commits = emptyList(), truncated = false)
        }

        val head = builtCommit(app, imageName) ?: throw BusinessException(ErrorCode.RELEASE_COMMITS_NOT_FOUND)
        val commits =
            if (previousImageName == null) {
                val template = templateProject(app) ?: throw BusinessException(ErrorCode.RELEASE_COMMITS_NOT_FOUND)
                gitLabClient.compareCommits(repoPath, template.defaultBranch ?: DEFAULT_BRANCH, head, template.id)
            } else {
                val base = builtCommit(app, previousImageName) ?: throw BusinessException(ErrorCode.RELEASE_COMMITS_NOT_FOUND)
                gitLabClient.compareCommits(repoPath, base, head)
            } ?: throw BusinessException(ErrorCode.RELEASE_COMMITS_NOT_FOUND)

        val changes = commits.filter { it.parentIds.size <= 1 }.sortedByDescending { it.committedDate }
        return ReleaseCommitsResponse.of(
            projectId = projectId,
            imageName = imageName,
            previousImageName = previousImageName,
            commits = changes.take(MAX_COMMITS),
            truncated = changes.size > MAX_COMMITS,
        )
    }

    /**
     * 이미지를 빌드한 커밋입니다. 개발·공개 주소의 release 중 이 이미지를 가리키는 것의 Jenkins 빌드 결과에서 읽습니다.
     * 공개 요청 보안 검사([kr.co.gscode.deployment.rag.PublishSecurityCheck])도 이 커밋의 기획서를 읽습니다. 찾지 못하면 null입니다.
     */
    fun builtCommit(
        app: App,
        imageName: String,
    ): String? {
        if (!manifestStore.isEnabled) {
            log.warn("배포 정의 저장소 설정이 없어 이미지의 커밋을 찾을 수 없습니다. projectId={}", app.id)
            return null
        }
        val directory = AppDirectory(app)
        val release =
            Routing.parse(manifestStore.read(directory.routingFile)).releases.firstOrNull { release ->
                ReleaseManifest.parse(manifestStore.read(directory.releaseFile(release)))?.reference == imageName
            } ?: run {
                log.warn("이미지를 가리키는 release가 없습니다. projectId={} imageName={}", app.id, imageName)
                return null
            }
        val report = jenkinsClient.findRun(app.pipelineJobName, release)?.report
        // 같은 release의 빌드인지 결과 파일의 이미지로 한 번 더 확인합니다.
        if (report?.imageName != imageName || report.commitSha.isNullOrBlank()) {
            log.warn("release의 빌드 기록에서 커밋을 찾지 못했습니다. projectId={} release={}", app.id, release)
            return null
        }
        return report.commitSha
    }

    /** 템플릿 저장소입니다. 앱 저장소는 이 저장소를 Fork해 만들었습니다(ADR 0018). */
    private fun templateProject(app: App): GitLabProject? =
        GitLabRepoPath.parse(app.template.repoUrl, gitLab.host)?.let(gitLabClient::findProject)

    private fun checkOwnerOrAdmin(
        app: App,
        memberId: Long,
    ) {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    companion object {
        /** 변경 내역(2000자)에 담을 만큼만 줍니다. */
        const val MAX_COMMITS = 50
        private const val DEFAULT_BRANCH = "main"
    }
}
