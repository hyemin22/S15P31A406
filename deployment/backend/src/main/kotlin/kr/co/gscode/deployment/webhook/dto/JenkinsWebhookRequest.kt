package kr.co.gscode.deployment.webhook.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import kr.co.gscode.deployment.jenkins.PipelineStatus

/**
 * Jenkins 웹훅(HOOK-01)의 파이프라인 완료 알림입니다. 파이프라인(infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile)은
 * 빌드 첨부 파일(pipeline-result.json)과 같은 본문을 보내고, 플랫폼은 그중 아래 필드만 읽습니다(나머지는 무시).
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 */
data class JenkinsWebhookRequest(
    /** 배포 플랫폼이 파이프라인을 실행할 때 넘긴 배포 ID([kr.co.gscode.deployment.deploy.domain.DeploymentId])입니다. */
    @field:NotBlank(message = REQUIRED)
    val requestId: String?,
    @field:NotNull(message = REQUIRED)
    val projectId: Long?,
    @field:NotNull(message = REQUIRED)
    val result: PipelineResult?,
    @field:NotNull(message = REQUIRED)
    val buildNumber: Int?,
    val durationMs: Long? = null,
    /** 저장한 이미지입니다. 이미지 저장 단계까지 가지 못했으면 null입니다. */
    val imageName: String? = null,
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** Jenkins 빌드 결과(`currentBuild.currentResult`)입니다. */
enum class PipelineResult {
    SUCCESS,
    UNSTABLE,
    FAILURE,
    NOT_BUILT,
    ABORTED,
    ;

    /** 배포 상태로 바꿉니다. DEP-06(RestJenkinsClient)과 같이 중단·미실행은 취소, 나머지는 실패입니다. */
    val pipelineStatus: PipelineStatus
        get() =
            when (this) {
                SUCCESS -> PipelineStatus.SUCCEEDED
                ABORTED, NOT_BUILT -> PipelineStatus.CANCELED
                UNSTABLE, FAILURE -> PipelineStatus.FAILED
            }
}
