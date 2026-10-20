package kr.co.gscode.deployment.deploy.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.deploy.dto.DeploymentStartedResponse
import kr.co.gscode.deployment.deploy.dto.DevDeployRequest
import kr.co.gscode.deployment.deploy.service.DevDeploymentService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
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
    @PostMapping("/dev")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun dev(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: DevDeployRequest,
    ): ApiResponse<DeploymentStartedResponse> =
        ApiResponse(devDeploymentService.start(currentMemberProvider.currentMemberId(), projectId, checkNotNull(request.gitRef).trim()))

    /** DEP-02 공개 배포 요청. 승인자가 승인(APR-03)하면 공개됩니다. */
    @PostMapping("/release")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun release(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: ReleaseDeployRequest,
    ): ApiResponse<ReleaseRequestedResponse> =
        ApiResponse(publishRequestService.request(currentMemberProvider.currentMemberId(), projectId, request))
}
