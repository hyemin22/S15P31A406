package kr.co.gscode.deployment.project.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.project.dto.BranchResponse
import kr.co.gscode.deployment.project.dto.LinkRepoRequest
import kr.co.gscode.deployment.project.dto.ProjectRepoResponse
import kr.co.gscode.deployment.project.service.ProjectRepoService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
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
    @PostMapping("/fork")
    @ResponseStatus(HttpStatus.CREATED)
    fun fork(
        @PathVariable projectId: Long,
    ): ApiResponse<ProjectRepoResponse> = ApiResponse(projectRepoService.fork(currentMemberProvider.currentMemberId(), projectId))

    /** REPO-02 기존 저장소 연결 */
    @PostMapping("/link")
    @ResponseStatus(HttpStatus.CREATED)
    fun link(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: LinkRepoRequest,
    ): ApiResponse<ProjectRepoResponse> =
        ApiResponse(projectRepoService.link(currentMemberProvider.currentMemberId(), projectId, checkNotNull(request.repoUrl)))

    /** REPO-04 브랜치 목록 조회 */
    @GetMapping("/branches")
    fun branches(
        @PathVariable projectId: Long,
    ): ApiResponse<List<BranchResponse>> = ApiResponse(projectRepoService.branches(currentMemberProvider.currentMemberId(), projectId))
}
