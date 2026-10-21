package kr.co.gscode.deployment.deploy.service

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.deploy.dto.DeploymentStartedResponse
import kr.co.gscode.deployment.deploy.dto.PipelineResponse
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.PipelineTriggerRequest
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 개발 배포를 Jenkins 파이프라인으로 실행하고 진행 상황을 읽습니다.
 * 배포 기록은 DB에 두지 않고 Jenkins 빌드 기록에서 읽습니다. 성공한 빌드의 이미지는 웹훅(HOOK-01)을 받을 때 앱에 기록합니다.
 */
@Service
@Transactional(readOnly = true)
class DevDeploymentService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val jenkinsClient: JenkinsClient,
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
    private val deployManifestService: DeployManifestService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * DEP-01 개발 배포를 시작합니다. 소유자만 할 수 있고, [gitRef]는 저장소에 있는 브랜치 이름이나 커밋 SHA여야 합니다.
     * 같은 앱의 배포가 이미 진행 중이면 Jenkins가 앞의 배포가 끝날 때까지 기다렸다가 실행합니다.
     *
     * 공개 심사 중에는 개발 pod가 심사 대상이므로 바꿀 수 없습니다(ERR-DEP-08). 앱 행을 잠그고 확인해, 공개 배포 요청과 동시에 들어와도
     * 심사 대상이 바뀌지 않습니다.
     */
    @Transactional
    fun start(
        memberId: Long,
        projectId: Long,
        gitRef: String,
    ): DeploymentStartedResponse {
        require(gitRef.isNotBlank()) { "gitRef가 비어 있습니다." }
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        val repoPath = app.repoUrl ?: throw BusinessException(ErrorCode.REPO_NOT_LINKED)
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PENDING)) {
            throw BusinessException(ErrorCode.DEV_DEPLOY_BLOCKED_BY_REVIEW)
        }
        gitLabClient.findCommit(repoPath, gitRef) ?: throw BusinessException(ErrorCode.GIT_REF_NOT_FOUND)

        val deploymentId = DeploymentId.create(projectId)
        jenkinsClient.triggerPipeline(
            PipelineTriggerRequest(
                appJob = app.pipelineJobName,
                requestId = deploymentId.value,
                projectId = projectId,
                requesterId = memberId,
                repoUrl = cloneUrl(repoPath),
                gitRef = gitRef,
                appType = app.type,
            ),
        )
        return DeploymentStartedResponse(deploymentId.value, PipelineStatus.QUEUED)
    }

    /**
     * DEP-06 파이프라인 진행 상황. 형식이 틀리거나 Jenkins에 없는 배포 ID는 ERR-DEP-01입니다.
     * Jenkins 빌드가 성공했으면 마지막 개발 배포 단계는 Argo CD가 반영을 마쳤는지로 정합니다([DeployManifestService.devDeployStage]).
     */
    fun pipeline(deploymentId: String): PipelineResponse {
        val id = DeploymentId.parse(deploymentId) ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        val app = appRepository.findByIdOrNull(id.projectId) ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        val run = jenkinsClient.findRun(app.pipelineJobName, id.value) ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        val response = PipelineResponse.of(id.value, id.projectId, run)
        if (run.status != PipelineStatus.SUCCEEDED) return response
        val stage = deployManifestService.devDeployStage(app, id) ?: return response
        return response.withDevDeployStage(stage)
    }

    /** `app.repo_url`에는 GitLab 경로(`group/project`)만 저장하므로 Clone 주소를 만들어 넘깁니다. */
    private fun cloneUrl(repoPath: String): String {
        if (gitLab.baseUrl.isBlank()) {
            log.error("GitLab 주소(GITLAB_BASE_URL)가 없어 Clone 주소를 만들 수 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return "${gitLab.baseUrl.trimEnd('/')}/$repoPath.git"
    }
}
