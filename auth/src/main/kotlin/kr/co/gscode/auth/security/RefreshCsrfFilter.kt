package kr.co.gscode.auth.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.http.HttpMethod
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.web.filter.OncePerRequestFilter

// 쿠키 인증 API는 신뢰하는 Origin과 비단순 요청 헤더를 모두 요구합니다.
// 헤더는 비밀값이 아닙니다. 허용하지 않은 사이트는 CORS preflight를 통과하지 못합니다.
class RefreshCsrfFilter(
    private val properties: AuthProperties,
    private val errors: SecurityErrors,
) : OncePerRequestFilter() {
    // MVC와 동일한 경로 해석을 사용해 인코딩된 URL도 검사합니다.
    private val cookieEndpoints =
        listOf("/api/v1/auth/refresh", "/api/v1/auth/browser-token", "/api/v1/auth/logout").map {
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, it)
        }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (cookieEndpoints.any { it.matches(request) } &&
            (request.getHeader("Origin") !in properties.allowedOrigins || request.getHeader("X-CSRF-Protection") != "1")
        ) {
            errors.write(response, 403, "ERR-COMMON-03", "접근 권한이 없습니다.")
            return
        }
        chain.doFilter(request, response)
    }
}
