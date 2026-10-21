package kr.co.gscode.deployment.template.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.template.dto.TemplateResponse
import kr.co.gscode.deployment.template.service.TemplateService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/templates")
class TemplateController(
    private val templateService: TemplateService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** TMPL-01 템플릿 목록. 프로젝트 등록 화면의 선택 목록입니다. */
    @McpApi(
        name = "list_templates",
        apiId = "TMPL-01",
        description = "새 프로젝트에 쓸 수 있는 표준 템플릿(frontend: 조회 화면용 정적 앱, fullstack: 입력·저장이 있는 업무 앱)을 봅니다.",
        readOnly = true,
    )
    @GetMapping
    fun list(): ApiResponse<List<TemplateResponse>> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(templateService.listActive())
    }
}
