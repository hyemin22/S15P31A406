package kr.co.gscode.deployment.project.controller

import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.project.dto.CancelReviewRequest
import kr.co.gscode.deployment.project.dto.ChangeOwnerRequest
import kr.co.gscode.deployment.project.dto.DeployInfoResponse
import kr.co.gscode.deployment.project.dto.DevReleaseRevertResponse
import kr.co.gscode.deployment.project.dto.ExecutionRequest
import kr.co.gscode.deployment.project.dto.RestartBlockerResponse
import kr.co.gscode.deployment.project.dto.StartupFailureResponse
import kr.co.gscode.deployment.project.service.InternalProjectService
import kr.co.gscode.deployment.project.service.RestartCheckService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

/**
 * 운영 관리(ops)만 부르는 프로젝트 내부 API입니다(S15P31A406-237). 보안 설정이 `/internal` 아래 경로를 운영 관리 서비스 토큰
 * (`OPS_DEPLOYMENT_INTERNAL`)으로만 엽니다. 사용자 API가 아니므로 MCP 도구로 열지 않습니다.
 */
@RestController
@RequestMapping("/internal/v1/projects")
class InternalProjectController(
    private val internalProjectService: InternalProjectService,
    private val restartCheckService: RestartCheckService,
) {
    /** 앱들의 마지막 배포 시각과 리소스 상한. 한 번에 최대 100개이고, 없는 앱은 목록에서 빠집니다. */
    @GetMapping("/deploy-info")
    fun deployInfo(
        @RequestParam @Size(min = 1, max = MAX_PROJECTS, message = "1개 이상 100개 이하여야 합니다.") projectIds: List<Long>,
    ): ApiResponse<List<DeployInfoResponse>> = ApiResponse(internalProjectService.deployInfo(projectIds))

    /** 담당 현업자 변경(PROJ-06 내부용). 성공하면 204입니다. */
    @PatchMapping("/{projectId}/owner")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changeOwner(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: ChangeOwnerRequest,
    ) = internalProjectService.changeOwner(projectId, checkNotNull(request.ownerId))

    /** 실행 정지·재개(운영 관리 중지·재시작). 환경 주소가 가리키는 release의 pod 수를 0 또는 기본값으로 바꿉니다. 성공하면 204입니다. */
    @PutMapping("/{projectId}/execution")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun execution(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: ExecutionRequest,
    ) = internalProjectService.setExecution(projectId, checkNotNull(request.env), checkNotNull(request.running), request.operationId)

    /** 재시작 전 점검(S15P31A406-398). 재시작하면 띄울 release를 환경마다 점검해 띄울 수 없는 이유와 할 일을 돌려줍니다. 비어 있으면 재시작할 수 있습니다. */
    @GetMapping("/{projectId}/restart-check")
    fun restartCheck(
        @PathVariable projectId: Long,
    ): ApiResponse<List<RestartBlockerResponse>> = ApiResponse(restartCheckService.check(projectId))

    /** 기동 실패 감지(S15P31A406-398). 재시작·복구를 시작한 [since] 뒤에 [env] 주소의 release에서 생긴, 기다려도 풀리지 않는 실패 원인입니다. */
    @GetMapping("/{projectId}/startup-failure")
    fun startupFailure(
        @PathVariable projectId: Long,
        @RequestParam env: RouteEnv,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) since: OffsetDateTime,
    ): ApiResponse<StartupFailureResponse> = ApiResponse(restartCheckService.startupFailure(projectId, env, since))

    /** 실패한 release 정리(S15P31A406-399). 확인용 주소를 마지막으로 정상 기동한 release로 되돌리고 정리한·되돌린 release를 돌려줍니다. */
    @PostMapping("/{projectId}/dev-release/revert")
    fun revertDevRelease(
        @PathVariable projectId: Long,
    ): ApiResponse<DevReleaseRevertResponse> = ApiResponse(internalProjectService.revertDevRelease(projectId))

    /** 실행 자원 제거(운영 관리 최종 정리). 비활성 앱도 두 환경을 한 번에 지웁니다. 성공하면 204입니다. */
    @DeleteMapping("/{projectId}/resources")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteResources(
        @PathVariable projectId: Long,
    ) = internalProjectService.deleteResources(projectId)

    /** 승인 대기 공개 요청 취소(운영 관리 중지). 대기 요청이 없어도 204입니다. */
    @PostMapping("/{projectId}/publish-requests/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelReview(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: CancelReviewRequest,
    ) = internalProjectService.cancelReview(projectId, checkNotNull(request.reason), request.actorId, request.operationId)

    private companion object {
        /** 운영 관리 앱 목록 한 페이지의 최대 크기와 같습니다. */
        const val MAX_PROJECTS = 100
    }
}
