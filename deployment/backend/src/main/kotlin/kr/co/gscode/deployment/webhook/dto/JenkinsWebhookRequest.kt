package kr.co.gscode.deployment.webhook.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull

/**
 * Jenkins 웹훅(HOOK-01)의 파이프라인 완료 알림입니다. 필드는 파이프라인(infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile)이 보내는 값과 맞춥니다.
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 */
data class JenkinsWebhookRequest(
    /** 배포 플랫폼이 파이프라인을 실행할 때 넘긴 ID([kr.co.gscode.deployment.jenkins.QueuedPipeline.requestId])입니다. */
    @field:NotBlank(message = REQUIRED)
    val requestId: String?,
    @field:NotNull(message = REQUIRED)
    val projectId: Long?,
    @field:NotNull(message = REQUIRED)
    val result: PipelineResult?,
    @field:NotNull(message = REQUIRED)
    val buildNumber: Int?,
    val buildUrl: String? = null,
    val durationMs: Long? = null,
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** Jenkins 빌드 결과(`currentBuild.currentResult`)입니다. */
enum class PipelineResult { SUCCESS, UNSTABLE, FAILURE, NOT_BUILT, ABORTED }
