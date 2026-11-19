package kr.co.gscode.auth.oidc

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import org.springframework.dao.DataAccessException
import org.springframework.web.filter.OncePerRequestFilter

class OidcStartFilter(
    private val startPaths: Set<String>,
    private val requests: ConcurrentOidcRequestRepository,
    private val cookies: BrowserCookies,
    private val errors: AppAccessErrors,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.method != "GET" || request.requestURI !in startPaths

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        try {
            requests.validateStart(request)
            // 중앙 브라우저 쿠키가 중복이면 여기서 거절합니다. 값은 콜백에서 다시 읽습니다.
            cookies.read(request)
            chain.doFilter(request, response)
        } catch (failure: AppAccessFailure) {
            errors.write(response, failure.status)
        } catch (_: org.springframework.security.authentication.BadCredentialsException) {
            errors.write(response, 401)
        } catch (_: DataAccessException) {
            errors.write(response, 503)
        }
    }
}
