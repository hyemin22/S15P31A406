package kr.co.gscode.auth.saml

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import org.springframework.dao.DataAccessException
import org.springframework.web.filter.OncePerRequestFilter

class SamlStartFilter(
    private val requests: ConcurrentSamlRequestRepository,
    private val cookies: kr.co.gscode.auth.appaccess.controller.BrowserCookies,
    private val appErrors: AppAccessErrors,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.method != "GET" || !request.requestURI.startsWith("/saml2/authenticate/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        try {
            requests.validateStart(request)
            // 외부 IdP의 POST에는 Lax 쿠키가 오지 않으므로 시작 요청에서 세션에 연결합니다.
            cookies.read(request)?.let { request.getSession(true).setAttribute(ConcurrentSamlRequestRepository.BROWSER_TOKEN, it) }
            chain.doFilter(request, response)
        } catch (failure: AppAccessFailure) {
            appErrors.write(response, failure.status)
        } catch (_: org.springframework.security.authentication.BadCredentialsException) {
            appErrors.write(response, 401)
        } catch (_: DataAccessException) {
            appErrors.write(response, 503)
        }
    }
}
