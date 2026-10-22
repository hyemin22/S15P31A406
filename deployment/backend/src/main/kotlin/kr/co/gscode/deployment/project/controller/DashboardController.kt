package kr.co.gscode.deployment.project.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.project.dto.DashboardResponse
import kr.co.gscode.deployment.project.service.ProjectService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/dashboard")
class DashboardController(
    private val projectService: ProjectService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** PROJ-08 내 대시보드 */
    @McpApi(
        name = "get_my_dashboard",
        apiId = "PROJ-08",
        description = "내가 담당한 앱의 진행 단계(만드는 중, 승인 대기, 운영 중, 중지)별 개수와 앱마다 저장소·확인용 배포·최근 공개 요청을 봅니다.",
        readOnly = true,
    )
    @GetMapping("/me")
    fun me(): ApiResponse<DashboardResponse> = ApiResponse(projectService.dashboard(currentMemberProvider.currentMemberId()))
}
