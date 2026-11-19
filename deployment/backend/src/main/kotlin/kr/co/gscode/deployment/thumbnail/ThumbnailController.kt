package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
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
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import org.springframework.web.multipart.MultipartFile

/**
 * PROJ-12~15 앱 썸네일 조회·올리기·지우기·자동 촬영 요청(S15P31A406-261·291). 앱 스토어 카드와 앱 상세가 씁니다.
 * 파일 없이 부르는 PROJ-15만 MCP 도구로 엽니다(S15P31A406-298). 이미지 파일을 주고받는 PROJ-12~14는 포털 전용입니다.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/thumbnail")
class ThumbnailController(
    private val thumbnailService: ThumbnailService,
    private val thumbnailCaptureService: ThumbnailCaptureService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /**
     * PROJ-12 썸네일 이미지. 본문은 이미지 그대로입니다. 썸네일은 앱 화면을 찍은 것이라 공개 범위가 바뀌면 바로 숨겨야 하므로(S15P31A406-424)
     * 오래 캐시하지 않고 쓸 때마다 다시 확인합니다(`private, no-cache`). 버전이 같으면 이미지를 읽지 않고 304로 답합니다(ETag).
     * `v`는 썸네일을 바꾸면 주소가 달라지게 하는 값이라 서버는 읽지 않습니다.
     * 사용자가 올린 파일이므로 다른 형식으로 해석하지 않게 하고(nosniff), 주소를 문서로 열어도 아무것도 실행하지 않게 합니다(CSP).
     * 이미지는 힙에 다 올리지 않고 저장소에서 읽는 대로 응답으로 흘려 보냅니다. 스트림은 응답을 다 쓴 뒤 Spring이 닫습니다(S15P31A406-602).
     */
    @McpExcluded(FILE_ONLY)
    @GetMapping
    fun get(
        @PathVariable projectId: Long,
        @RequestParam(required = false) v: String?,
        request: WebRequest,
    ): ResponseEntity<InputStreamResource>? {
        val memberId = currentMemberProvider.currentMemberId()
        if (request.checkNotModified(etag(thumbnailService.version(memberId, projectId)))) return null
        val content = thumbnailService.get(memberId, projectId)
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType(content.type.contentType))
            .contentLength(content.image.length)
            .cacheControl(CacheControl.noCache().cachePrivate())
            .eTag(etag(content.version))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .inline()
                    .filename("thumbnail.${content.type.extension}")
                    .build()
                    .toString(),
            ).header("X-Content-Type-Options", "nosniff")
            .header("Content-Security-Policy", "default-src 'none'; sandbox")
            .body(InputStreamResource(content.image.stream))
    }

    private fun etag(version: String) = "\"" + version + "\""

    /** PROJ-13 썸네일 올리기. multipart의 `file` 하나(PNG·JPG·WebP, 2MB 이하)를 받아 이전 썸네일을 바꿉니다. */
    @McpExcluded(FILE_ONLY)
    @PutMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(
        @PathVariable projectId: Long,
        @RequestPart("file") file: MultipartFile,
    ): ApiResponse<ThumbnailResponse> {
        val memberId = currentMemberProvider.currentMemberId()
        // 업로드 한도는 문의 첨부(100MB)에 맞춰 크므로, 2MB를 넘는 썸네일은 메모리로 읽기 전에 거절합니다.
        if (file.size > ThumbnailService.MAX_BYTES) throw BusinessException(ErrorCode.THUMBNAIL_TOO_LARGE)
        return ApiResponse(thumbnailService.upload(memberId, projectId, file.bytes))
    }

    /**
     * PROJ-15 썸네일 자동 촬영 요청(S15P31A406-291). 지금 확인용 주소의 첫 화면을 찍는 Jenkins Job을 실행하고 202로 바로 응답합니다.
     * 1~2분 뒤 HOOK-03으로 결과가 오면 직접 올린 썸네일이 있어도 바꿉니다. 화면은 PROJ-02를 몇 번 다시 읽어 바뀐 `thumbnailUrl`을 봅니다.
     * 현업자 AI 도구가 화면을 고쳐 확인용 배포를 다시 한 뒤 썸네일을 새로 찍게 MCP 도구로도 엽니다.
     */
    @McpApi(
        name = "capture_thumbnail",
        apiId = "PROJ-15",
        destructive = true,
        description =
            "사용자 동의 후 내 앱의 확인용 주소 첫 화면을 다시 찍어 앱 썸네일로 씁니다. 직접 올린 썸네일도 바꿉니다. " +
                "비동기라 요청 ID만 돌려주고 1~2분 뒤 get_project의 thumbnailUrl이 바뀝니다. 같은 앱은 1분 안에 다시 요청할 수 없습니다.",
    )
    @PostMapping("/capture")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun capture(
        @PathVariable projectId: Long,
    ): ApiResponse<ThumbnailCaptureResponse> =
        ApiResponse(thumbnailCaptureService.captureNow(currentMemberProvider.currentMemberId(), projectId))

    /** PROJ-14 썸네일 지우기. 지우면 화면은 기본 그림을 보여 줍니다. 썸네일이 없어도 204입니다. */
    @McpExcluded(FILE_ONLY)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable projectId: Long,
    ) = thumbnailService.delete(currentMemberProvider.currentMemberId(), projectId)
}

/** PROJ-12~14를 MCP 도구로 열지 않는 이유입니다. */
private const val FILE_ONLY =
    "이미지 파일을 주고받는 포털 화면 전용 API입니다(PROJ-12~14). AI 도구는 PROJ-01·02 응답의 thumbnailUrl로 썸네일이 있는지만 보고, " +
        "화면을 다시 찍을 때는 PROJ-15(capture_thumbnail)를 부릅니다."
