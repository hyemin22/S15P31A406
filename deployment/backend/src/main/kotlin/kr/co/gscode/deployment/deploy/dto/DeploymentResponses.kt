package kr.co.gscode.deployment.deploy.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.jenkins.StageReport
import kr.co.gscode.deployment.jenkins.StageStatus
import java.time.OffsetDateTime

/** 개발 배포 요청(DEP-01)입니다. */
data class DevDeployRequest(
    /** 빌드할 브랜치 이름이나 커밋 SHA입니다. 브랜치 목록(REPO-04)에서 고릅니다. */
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 255, message = "255자 이하여야 합니다.")
    val gitRef: String?,
)

/** 개발 배포를 시작한 결과입니다. DEP-01은 202 Accepted로 이 값을 돌려줍니다. */
data class DeploymentStartedResponse(
    val deploymentId: String,
    val status: PipelineStatus,
)

/**
 * DEP-06 파이프라인 진행 상황입니다. Jenkins 빌드 기록에서 그때그때 읽습니다.
 * 단계별 결과는 파이프라인이 끝난 뒤에 채워지고, 진행 중에는 비어 있습니다(실시간으로 보여 주지 않음).
 */
data class PipelineResponse(
    val deploymentId: String,
    val projectId: Long,
    val status: PipelineStatus,
    val gitRef: String?,
    /** 빌드한 커밋입니다. 저장소를 받기 전에 끝났거나 더미 파이프라인이면 null입니다. */
    val commitSha: String?,
    /** Jenkins 빌드 번호입니다. 빌드 로그 조회(DEP-10)에 씁니다. 앱 Job이 빌드를 시작하기 전에는 null입니다. */
    val buildNumber: Int?,
    val startedAt: OffsetDateTime?,
    /** 끝난 빌드의 전체 소요 시간입니다. */
    val durationMs: Long?,
    /** 처음으로 실패하거나 중단된 단계입니다. */
    val failedStage: String?,
    val stages: List<StageResponse>,
) {
    data class StageResponse(
        val name: String,
        val status: StageStatus,
        val durationMs: Long?,
    ) {
        companion object {
            fun of(stage: StageReport) = StageResponse(stage.name, stage.status, stage.durationMs)
        }
    }

    companion object {
        fun of(
            deploymentId: String,
            projectId: Long,
            run: PipelineRun,
        ): PipelineResponse {
            val stages = run.report?.stages.orEmpty()
            return PipelineResponse(
                deploymentId = deploymentId,
                projectId = projectId,
                status = run.status,
                gitRef = run.gitRef,
                commitSha = run.report?.commitSha,
                buildNumber = run.buildNumber,
                startedAt = run.startedAt,
                durationMs = run.durationMs,
                failedStage = stages.firstOrNull { it.status == StageStatus.FAILURE || it.status == StageStatus.ABORTED }?.name,
                stages = stages.map(StageResponse::of),
            )
        }
    }
}
