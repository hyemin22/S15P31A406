package kr.co.gscode.auth.mcp

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.service.SessionService
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter

/**
 * MCP 인가 화면(`/oauth2/authorize`)에서 배포 포털에 로그인한 사람을 알아봅니다. 포털 로그인 때 받은 브라우저 세션 쿠키(`__Host-gscode_browser`, SameSite=Lax)를 씁니다.
 * 인증 주체 이름은 회원 ID이며, 연결(`agent_client_connection.member_id`)에도 이 회원 ID로 남습니다.
 */
class BrowserSessionAuthenticationFilter(
    private val cookies: BrowserCookies,
    private val sessions: SessionService,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI != AUTHORIZATION_PATH

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val memberId = runCatching { cookies.read(request) }.getOrNull()?.let(sessions::browserMember)
        if (memberId != null) {
            val context = SecurityContextHolder.createEmptyContext()
            context.authentication = UsernamePasswordAuthenticationToken.authenticated(memberId.toString(), null, emptyList())
            SecurityContextHolder.setContext(context)
        }
        try {
            filterChain.doFilter(request, response)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    companion object {
        const val AUTHORIZATION_PATH = "/oauth2/authorize"
    }
}
