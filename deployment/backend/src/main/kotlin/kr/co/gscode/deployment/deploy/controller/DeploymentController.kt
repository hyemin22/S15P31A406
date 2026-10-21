package kr.co.gscode.deployment.deploy.controller

import kr.co.gscode.deployment.deploy.dto.PipelineResponse
import kr.co.gscode.deployment.deploy.service.DevDeploymentService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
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
    @McpApi(
        name = "get_pipeline_status",
        apiId = "DEP-06",
        description = "확인용 배포(배포 ID)의 상태와 검사·빌드·테스트·이미지 저장·확인용 배포 단계별 결과, 처음 실패한 단계를 봅니다.",
        readOnly = true,
    )
    @GetMapping("/{deploymentId}/pipeline")
    fun pipeline(
        @PathVariable deploymentId: String,
    ): ApiResponse<PipelineResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(devDeploymentService.pipeline(deploymentId))
    }
}
