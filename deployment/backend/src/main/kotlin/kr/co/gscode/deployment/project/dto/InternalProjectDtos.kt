package kr.co.gscode.deployment.project.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.manifest.RouteEnv
import java.time.OffsetDateTime

/** 운영 관리가 부르는 배포 정보(`GET /internal/v1/projects/deploy-info`)의 앱 한 건입니다. */
data class DeployInfoResponse(
    val projectId: Long,
    /** 배포가 있는 환경만. 운영(PROD)은 마지막 공개 승인 시각, 개발(DEV)은 시각을 기록하지 않아 null입니다. */
    val environments: List<DeployEnvironmentResponse>,
    /** pod 하나의 리소스 상한. 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)만, 나머지는 null입니다. */
    val limits: ResourceLimitsResponse?,
)

data class DeployEnvironmentResponse(
    /** `DEV` 또는 `PROD` */
    val env: String,
    val lastDeployedAt: OffsetDateTime?,
)

data class ResourceLimitsResponse(
    val cpuMillicores: Int,
    val memoryMiB: Int,
)

/** 운영 관리가 부르는 실행 정지·재개(`PUT /internal/v1/projects/{projectId}/execution`)의 본문입니다. */
data class ExecutionRequest(
    @field:NotNull(message = "필수 값입니다.")
    val env: RouteEnv?,
    @field:NotNull(message = "필수 값입니다.")
    val running: Boolean?,
    val operationId: Long? = null,
)

/**
 * 운영 관리 재시작 전 점검(`GET /internal/v1/projects/{projectId}/restart-check`)이 찾은, 띄울 수 없는 환경 하나입니다(S15P31A406-398).
 * [reason]은 이유, [action]은 할 일입니다. 운영 관리가 그대로 관리자에게 보여 줍니다.
 */
data class RestartBlockerResponse(
    val env: RouteEnv,
    val reason: String,
    val action: String,
)

/**
 * 운영 관리 「실패한 release 정리」(`POST /internal/v1/projects/{projectId}/dev-release/revert`, S15P31A406-399) 결과입니다.
 * [revertedFrom]은 정리한 실패한 release, [revertedTo]는 확인용 주소가 다시 가리키는 마지막 정상 release입니다.
 */
data class DevReleaseRevertResponse(
    val revertedFrom: String,
    val revertedTo: String,
)

/** 운영 관리 재시작·복구의 기동 실패 감지(`GET /internal/v1/projects/{projectId}/startup-failure`) 결과입니다. 실패를 찾지 못했으면 [reason]이 null입니다. */
data class StartupFailureResponse(
    val reason: String?,
)

/** 운영 관리가 부르는 공개 심사 취소(`POST /internal/v1/projects/{projectId}/publish-requests/cancel`)의 본문입니다. */
data class CancelReviewRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 500, message = "500자 이하로 입력해야 합니다.")
    val reason: String?,
    /** 앱 중지를 시작한 관리자. 시스템(정리 배치)이면 null */
    val actorId: Long?,
    val operationId: Long? = null,
)

/** 운영 관리가 부르는 담당 현업자 변경(`PATCH /internal/v1/projects/{projectId}/owner`)의 본문입니다. */
data class ChangeOwnerRequest(
    @field:NotNull(message = "필수 값입니다.")
    val ownerId: Long?,
)
