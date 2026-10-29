package kr.co.gscode.deployment.template.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.deployment.template.dto.AdminTemplateResponse
import kr.co.gscode.deployment.template.dto.TemplateResponse
import kr.co.gscode.deployment.template.dto.UpdateTemplateRequest
import kr.co.gscode.deployment.template.service.TemplateService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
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

/**
 * 관리자 전용 템플릿 관리입니다(S15P31A406-358). 운영 관리 「템플릿 관리」 화면이 부릅니다.
 * local이 아닌 환경은 보안 설정에서도 관리자 경로를 관리자에게만 엽니다. 템플릿 추가·삭제는 앱 타입 대응 코드도 바꿔야 해서 API로 두지 않습니다.
 */
@McpExcluded("관리자 전용 API입니다(TMPL-04·05). 현업자는 부를 수 없습니다.")
@RestController
@RequestMapping("/api/v1/admin/templates")
class AdminTemplateController(
    private val templateService: TemplateService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** TMPL-04 관리자 템플릿 목록 */
    @GetMapping
    fun list(): ApiResponse<List<AdminTemplateResponse>> =
        ApiResponse(templateService.listForAdmin(currentMemberProvider.currentMemberId()))

    /** TMPL-05 템플릿 수정 */
    @PutMapping("/{templateId}")
    fun update(
        @PathVariable templateId: Long,
        @Valid @RequestBody request: UpdateTemplateRequest,
    ): ApiResponse<AdminTemplateResponse> =
        ApiResponse(templateService.update(currentMemberProvider.currentMemberId(), templateId, request))
}
