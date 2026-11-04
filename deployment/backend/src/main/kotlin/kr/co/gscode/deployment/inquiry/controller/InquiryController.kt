package kr.co.gscode.deployment.inquiry.controller

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.inquiry.domain.InquiryCategory
import kr.co.gscode.deployment.inquiry.domain.InquirySource
import kr.co.gscode.deployment.inquiry.domain.InquiryStatus
import kr.co.gscode.deployment.inquiry.domain.InquiryType
import kr.co.gscode.deployment.inquiry.dto.CreateInquiryReplyRequest
import kr.co.gscode.deployment.inquiry.dto.CreateInquiryRequest
import kr.co.gscode.deployment.inquiry.dto.InquiryDetailResponse
import kr.co.gscode.deployment.inquiry.dto.InquirySummaryResponse
import kr.co.gscode.deployment.inquiry.dto.ProcessInquiryRequest
import kr.co.gscode.deployment.inquiry.service.InquiryService
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.deployment.mcp.McpToolExecutor
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/**
 * 배포 포털 문의 게시판(INQ-01~05 · 07, S15P31A406-434 · 490)입니다. 로그인한 사용자는 모두 문의를 보고(보안 사고 문의는 작성자 · 관리자만),
 * 답은 작성자와 관리자, 닫기 · 고치기는 작성자만 합니다. 관리자 처리(INQ-06)는 [AdminInquiryController]에 있습니다.
 */
@RestController
@RequestMapping("/api/v1/inquiries")
class InquiryController(
    private val inquiryService: InquiryService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** INQ-01 문의 접수. 새 문의는 201, 이미 접수된 같은 문의를 돌려주면 200(`duplicated: true`)입니다. */
    @McpApi(
        name = "create_inquiry",
        apiId = "INQ-01",
        description =
            "AI로 해결하기 어려운 오류·정책 질문을 관리자에게 문의합니다. 먼저 list_inquiries로 비슷한 문의를 찾아보고, " +
                "초안(제목·문의 유형·내용·관련 앱·오류 코드와 메시지 한 줄)을 사용자에게 보여 동의를 받은 뒤에만 부릅니다. " +
                "내용은 하려던 작업 → 발생한 문제 → 시도한 조치·결과 → 관리자 도움이 필요한 이유 → 요청 사항 순서로 쓰고, " +
                "대화 전체·비밀값·회사 데이터·로그 원문은 넣지 않습니다. 다른 사용자도 볼 수 있습니다(SECURITY_INCIDENT는 작성자·관리자만). " +
                "같은 문의가 이미 있으면 새로 만들지 않고 그 문의를 duplicated: true로 돌려줍니다. 응답의 inquiryId가 문의 번호, portalUrl이 상세 주소입니다.",
        requiresUserInteraction = true,
    )
    @PostMapping
    fun create(
        @Valid @RequestBody request: CreateInquiryRequest,
        @RequestHeader(name = McpToolExecutor.CLIENT_HEADER, required = false) client: String?,
    ): ResponseEntity<ApiResponse<InquiryDetailResponse>> {
        val source = if (client == McpToolExecutor.CLIENT_MCP) InquirySource.MCP else InquirySource.PORTAL
        val inquiry = inquiryService.create(currentMemberProvider.currentMemberId(), request, source)
        if (inquiry.duplicated == true) return ResponseEntity.ok(ApiResponse(inquiry))
        return ResponseEntity.created(URI.create("/api/v1/inquiries/${inquiry.inquiryId}")).body(ApiResponse(inquiry))
    }

    /** INQ-02 문의 목록 */
    @McpApi(
        name = "list_inquiries",
        apiId = "INQ-02",
        description =
            "문의를 최근 변경순으로 봅니다. mine=true면 내가 올린 문의만 봅니다. keyword로 제목·작성자 이름을 찾고 " +
                "status·category·inquiryType으로 거릅니다. 문의를 올리기 전에 비슷한 문의와 관리자 답이 있는지 찾을 때도 씁니다.",
        readOnly = true,
    )
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "false") mine: Boolean,
        @RequestParam(required = false) status: InquiryStatus?,
        @RequestParam(required = false) category: InquiryCategory?,
        @RequestParam(required = false) inquiryType: InquiryType?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(defaultValue = "1") @Min(1, message = "1 이상이어야 합니다.") page: Int,
        @RequestParam(defaultValue = "10") @Min(1, message = "1 이상이어야 합니다.") @Max(100, message = "100 이하여야 합니다.") size: Int,
    ): PageResponse<InquirySummaryResponse> =
        inquiryService.list(currentMemberProvider.currentMemberId(), mine, status, category, inquiryType, keyword, page, size)

    /** INQ-03 문의 상세 */
    @McpApi(
        name = "get_inquiry",
        apiId = "INQ-03",
        description = "문의 하나의 본문·오류 정보·관리자 답과 상태 변경 기록을 봅니다. 상태가 NEED_INFO면 관리자가 무엇을 물었는지 확인합니다.",
        readOnly = true,
    )
    @GetMapping("/{inquiryId}")
    fun detail(
        @PathVariable inquiryId: Long,
    ): ApiResponse<InquiryDetailResponse> = ApiResponse(inquiryService.detail(currentMemberProvider.currentMemberId(), inquiryId))

    /** INQ-04 답 달기 */
    @McpApi(
        name = "add_inquiry_reply",
        apiId = "INQ-04",
        description =
            "내가 올린 문의에 답을 덧붙입니다(관리자의 추가 정보 요청에 답할 때 등). 답 초안을 사용자에게 보여 동의를 받은 뒤에만 부르고, " +
                "비밀값·회사 데이터·로그 원문은 넣지 않습니다. 남의 문의에는 답할 수 없습니다.",
        requiresUserInteraction = true,
    )
    @PostMapping("/{inquiryId}/replies")
    @ResponseStatus(HttpStatus.CREATED)
    fun reply(
        @PathVariable inquiryId: Long,
        @Valid @RequestBody request: CreateInquiryReplyRequest,
    ): ApiResponse<InquiryDetailResponse> =
        ApiResponse(inquiryService.reply(currentMemberProvider.currentMemberId(), inquiryId, checkNotNull(request.content)))

    /** INQ-07 문의 고치기(S15P31A406-490) */
    @McpApi(
        name = "update_inquiry",
        apiId = "INQ-07",
        description =
            "내가 올린 종료 전 문의의 글을 고칩니다. 접수(create_inquiry)와 같은 항목을 모두 보내고, 빠진 선택 항목(projectId·errorCode·errorMessage)은 비웁니다. " +
                "먼저 get_inquiry로 지금 글을 읽고, 고친 초안을 사용자에게 보여 동의를 받은 뒤에만 부릅니다. " +
                "비밀값·회사 데이터·로그 원문은 넣지 않습니다. 상태는 그대로이고 고친 기록이 남으며 관리자에게 알립니다. 남의 문의는 고칠 수 없습니다.",
        requiresUserInteraction = true,
    )
    @PatchMapping("/{inquiryId}")
    fun edit(
        @PathVariable inquiryId: Long,
        @Valid @RequestBody request: CreateInquiryRequest,
    ): ApiResponse<InquiryDetailResponse> = ApiResponse(inquiryService.edit(currentMemberProvider.currentMemberId(), inquiryId, request))

    /** INQ-05 문의 닫기 */
    @McpExcluded(reason = "종료하면 다시 열 수 없으므로 포털에서만 닫습니다.")
    @PostMapping("/{inquiryId}/close")
    fun close(
        @PathVariable inquiryId: Long,
    ): ApiResponse<InquiryDetailResponse> = ApiResponse(inquiryService.close(currentMemberProvider.currentMemberId(), inquiryId))
}

/** 관리자 문의 처리(INQ-06)입니다. local이 아닌 환경은 보안 설정에서도 관리자 경로를 관리자에게만 엽니다. */
@McpExcluded("관리자 전용 API입니다(INQ-06). 현업자는 부를 수 없습니다.")
@RestController
@RequestMapping("/api/v1/admin/inquiries")
class AdminInquiryController(
    private val inquiryService: InquiryService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** INQ-06 문의 처리. 상태 · 문의 유형 변경과 답을 한 번에 남깁니다. */
    @PatchMapping("/{inquiryId}")
    fun process(
        @PathVariable inquiryId: Long,
        @Valid @RequestBody request: ProcessInquiryRequest,
    ): ApiResponse<InquiryDetailResponse> = ApiResponse(inquiryService.process(currentMemberProvider.currentMemberId(), inquiryId, request))
}
