package kr.co.gscode.deployment.project.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.project.dto.BranchResponse
import kr.co.gscode.deployment.project.dto.ProjectRepoResponse
import kr.co.gscode.deployment.project.service.ProjectRepoService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/projects/{projectId}/repository")
class ProjectRepoController(
    private val projectRepoService: ProjectRepoService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** REPO-01 템플릿 저장소 Fork */
    @McpApi(
        name = "create_repository",
        apiId = "REPO-01",
        description = "저장소 없이 등록된 예전 프로젝트에 표준 템플릿으로 GitLab 저장소를 만들고 회사 메일로 Developer 초대합니다. 새 프로젝트는 등록할 때 저장소가 함께 만들어지므로 부르지 않습니다.",
    )
    @PostMapping("/fork")
    @ResponseStatus(HttpStatus.CREATED)
    fun fork(
        @PathVariable projectId: Long,
    ): ApiResponse<ProjectRepoResponse> = ApiResponse(projectRepoService.fork(currentMemberProvider.currentMemberId(), projectId))

    /** REPO-04 브랜치 목록 조회 */
    @McpApi(
        name = "list_branches",
        apiId = "REPO-04",
        description = "내 프로젝트 저장소의 브랜치와 각 브랜치의 최근 커밋을 봅니다. 기본 브랜치가 맨 앞입니다. 확인용 배포할 브랜치를 고를 때 씁니다.",
        readOnly = true,
    )
    @GetMapping("/branches")
    fun branches(
        @PathVariable projectId: Long,
    ): ApiResponse<List<BranchResponse>> = ApiResponse(projectRepoService.branches(currentMemberProvider.currentMemberId(), projectId))
}
