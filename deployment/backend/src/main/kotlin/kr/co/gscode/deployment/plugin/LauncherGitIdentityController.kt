package kr.co.gscode.deployment.plugin

import jakarta.servlet.http.HttpServletRequest
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@McpExcluded("인증된 설치 파일 다운로드에서 발급한 짧은 설정 전용 티켓을 설치기가 교환합니다. AI가 사용자 정보를 대신 입력하거나 다른 회원을 지정하지 않습니다.")
@RestController
class LauncherGitIdentityController(
    private val identities: LauncherGitIdentityService,
) {
    @PostMapping(LauncherDownloadTickets.IDENTITY_PATH, consumes = [MediaType.APPLICATION_FORM_URLENCODED_VALUE])
    fun resolve(
        @RequestParam ticket: String,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<InstallerGitIdentity>> {
        if (request.queryString != null) throw BusinessException(ErrorCode.INVALID_REQUEST)
        return ResponseEntity
            .ok()
            .contentType(MediaType("application", "json", Charsets.UTF_8))
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse(identities.resolve(ticket)))
    }
}
