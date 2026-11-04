package kr.co.gscode.deployment.inquiry.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.inquiry.dto.InquiryAttachmentResponse
import kr.co.gscode.deployment.inquiry.service.InquiryAttachmentService
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.core.io.InputStreamResource
import org.springframework.http.CacheControl
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.nio.charset.StandardCharsets

/**
 * 문의 첨부(INQ-08~10, S15P31A406-491)입니다. 글 · 답에 스크린샷 · 파일을 붙이고 내려받습니다.
 * 파일은 사용자가 포털에서 직접 다루므로 MCP 도구로 열지 않습니다.
 */
@McpExcluded("첨부 파일은 사용자가 포털에서 직접 올리고 받습니다(INQ-08~10).")
@RestController
@RequestMapping("/api/v1/inquiries/{inquiryId}/attachments")
class InquiryAttachmentController(
    private val attachmentService: InquiryAttachmentService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** INQ-08 첨부 올리기. multipart의 `file` 하나를 글(`replyId` 없음) 또는 답에 붙입니다. */
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun upload(
        @PathVariable inquiryId: Long,
        @RequestParam(required = false) replyId: Long?,
        @RequestPart("file") file: MultipartFile,
    ): ApiResponse<InquiryAttachmentResponse> =
        ApiResponse(attachmentService.upload(currentMemberProvider.currentMemberId(), inquiryId, replyId, file))

    /** INQ-09 첨부 내려받기. 브라우저가 열지 않고 내려받도록 `attachment`로 주고 형식 추측을 막습니다. */
    @GetMapping("/{attachmentId}")
    fun download(
        @PathVariable inquiryId: Long,
        @PathVariable attachmentId: Long,
    ): ResponseEntity<InputStreamResource> {
        val file = attachmentService.download(currentMemberProvider.currentMemberId(), inquiryId, attachmentId)
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType(file.attachment.contentType))
            .contentLength(file.attachment.sizeBytes)
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(file.attachment.fileName, StandardCharsets.UTF_8)
                    .build()
                    .toString(),
            ).header("X-Content-Type-Options", "nosniff")
            .cacheControl(CacheControl.noStore())
            .body(InputStreamResource(file.content))
    }

    /** INQ-10 첨부 빼기. 파일은 지우지 않습니다. */
    @DeleteMapping("/{attachmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(
        @PathVariable inquiryId: Long,
        @PathVariable attachmentId: Long,
    ) {
        attachmentService.remove(currentMemberProvider.currentMemberId(), inquiryId, attachmentId)
    }
}
