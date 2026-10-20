package kr.co.gscode.deployment.deploy.controller

import kr.co.gscode.deployment.deploy.dto.PipelineResponse
import kr.co.gscode.deployment.deploy.service.DevDeploymentService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/deployments")
class DeploymentController(
    private val devDeploymentService: DevDeploymentService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DEP-06 파이프라인 진행 상황 */
    @GetMapping("/{deploymentId}/pipeline")
    fun pipeline(
        @PathVariable deploymentId: String,
    ): ApiResponse<PipelineResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(devDeploymentService.pipeline(deploymentId))
    }
}
