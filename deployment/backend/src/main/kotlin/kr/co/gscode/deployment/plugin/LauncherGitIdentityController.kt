package kr.co.gscode.deployment.plugin

import jakarta.servlet.http.HttpServletRequest
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@McpExcluded("포털의 설치 확인에서 현재 로그인 사용자와 실행 중인 PC 도우미를 연결하는 전용 API입니다. AI가 사용자 정보를 대신 입력하거나 다른 회원을 지정하지 않습니다.")
@RestController
class LauncherGitIdentityController(
    private val identities: LauncherGitIdentityService,
    private val tickets: LauncherDownloadTickets,
    private val member: CurrentMemberProvider,
) {
    @PostMapping(LauncherDownloadTickets.IDENTITY_TICKETS_PATH)
    fun issue(
        @RequestBody input: LauncherIdentityRequest,
    ): ResponseEntity<ApiResponse<LauncherIdentityTicket>> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ApiResponse(tickets.issueIdentity(member.currentMemberId(), input.requestId, input.challenge)),
        )

    @PostMapping(LauncherDownloadTickets.IDENTITY_PATH, consumes = [MediaType.APPLICATION_FORM_URLENCODED_VALUE])
    fun resolve(
        @RequestParam ticket: String,
        @RequestParam requestId: String,
        @RequestParam verifier: String,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<InstallerGitIdentity>> {
        if (request.queryString != null) throw BusinessException(ErrorCode.INVALID_REQUEST)
        return ResponseEntity
            .ok()
            .contentType(MediaType("application", "json", Charsets.UTF_8))
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse(identities.resolve(ticket, requestId, verifier)))
    }
}

data class LauncherIdentityRequest(
    val requestId: String,
    val challenge: String,
)
