package kr.co.gscode.deployment.project.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.project.dto.CreateProjectRequest
import kr.co.gscode.deployment.project.dto.DomainCheckResponse
import kr.co.gscode.deployment.project.dto.ProjectDetailResponse
import kr.co.gscode.deployment.project.service.ProjectService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI

@RestController
@RequestMapping("/api/v1/projects")
class ProjectController(
    private val projectService: ProjectService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** PROJ-03 도메인 사용 가능 여부 확인 */
    @GetMapping("/domain-check")
    fun checkDomain(
        @RequestParam domain: String,
    ): ApiResponse<DomainCheckResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(projectService.checkDomain(domain))
    }

    /** PROJ-04 프로젝트 등록 */
    @PostMapping
    fun create(
        @Valid @RequestBody request: CreateProjectRequest,
    ): ResponseEntity<ApiResponse<ProjectDetailResponse>> {
        val project = projectService.create(currentMemberProvider.currentMemberId(), request)
        return ResponseEntity
            .created(URI.create("/api/v1/projects/${project.projectId}"))
            .body(ApiResponse(project))
    }

    /** PROJ-02 프로젝트 상세 조회 */
    @GetMapping("/{projectId}")
    fun get(
        @PathVariable projectId: Long,
    ): ApiResponse<ProjectDetailResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(projectService.get(projectId))
    }
}
