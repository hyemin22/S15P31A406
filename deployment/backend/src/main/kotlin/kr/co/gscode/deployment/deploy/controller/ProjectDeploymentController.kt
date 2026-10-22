package kr.co.gscode.deployment.deploy.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.deploy.dto.DeploymentStartedResponse
import kr.co.gscode.deployment.deploy.dto.DevDeployRequest
import kr.co.gscode.deployment.deploy.service.DevDeploymentService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.publish.dto.ReleaseDeployRequest
import kr.co.gscode.deployment.publish.dto.ReleaseRequestedResponse
import kr.co.gscode.deployment.publish.service.PublishRequestService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 프로젝트의 배포 요청입니다. 둘 다 끝까지 기다리지 않으므로 202 Accepted로 응답합니다. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/deployments")
class ProjectDeploymentController(
    private val devDeploymentService: DevDeploymentService,
    private val publishRequestService: PublishRequestService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DEP-01 개발 배포 요청. 진행 상황은 DEP-06으로 봅니다. */
    @McpApi(
        name = "request_dev_deploy",
        apiId = "DEP-01",
        description = "내 프로젝트의 브랜치나 커밋(gitRef)을 검사·빌드해 확인용 주소에 배포합니다. 끝까지 기다리지 않고 배포 ID를 돌려주므로 get_pipeline_status로 진행 상황을 봅니다.",
    )
    @PostMapping("/dev")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun dev(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: DevDeployRequest,
    ): ApiResponse<DeploymentStartedResponse> =
        ApiResponse(devDeploymentService.start(currentMemberProvider.currentMemberId(), projectId, checkNotNull(request.gitRef).trim()))

    /** DEP-02 공개 배포 요청. 승인자가 승인(APR-03)하면 공개됩니다. */
    @McpApi(
        name = "request_release_deploy",
        apiId = "DEP-02",
        description = "확인용 주소에 떠 있는 버전(get_project의 developImageName)을 공개해 달라고 요청합니다. 변경 내역과 사용할 데이터 소스를 함께 보내며, 승인자가 승인하면 모든 직원이 씁니다.",
    )
    @PostMapping("/release")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun release(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: ReleaseDeployRequest,
    ): ApiResponse<ReleaseRequestedResponse> =
        ApiResponse(publishRequestService.request(currentMemberProvider.currentMemberId(), projectId, request))
}
