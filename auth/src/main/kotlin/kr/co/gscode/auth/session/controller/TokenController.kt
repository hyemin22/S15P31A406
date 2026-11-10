package kr.co.gscode.auth.session.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.service.SessionService
import org.springframework.dao.DataAccessException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.transaction.TransactionException
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI

@RestController
class TokenController(
    private val sessions: SessionService,
    private val cookies: RefreshCookies,
    private val browsers: BrowserCookies,
    private val errors: SecurityErrors,
    properties: AuthProperties,
) {
    private val portalOrigin = URI(properties.successUrl).let { "${it.scheme}://${it.rawAuthority}" }

    @PostMapping("/api/v1/auth/refresh")
    fun refresh(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Any? =
        try {
            val token = cookies.read(request)
            val pair = sessions.refresh(token ?: throw BadCredentialsException("토큰이 없습니다."))
            cookies.set(response, pair.refresh)
            response.setHeader("Cache-Control", "no-store")
            response.setHeader("Pragma", "no-cache")
            mapOf("data" to mapOf("accessToken" to pair.accessToken, "tokenType" to "Bearer", "expiresIn" to pair.expiresIn))
        } catch (_: org.springframework.transaction.TransactionException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        } catch (_: DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        } catch (_: TransactionException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        } catch (_: BadCredentialsException) {
            cookies.clear(response)
            errors.write(response, 401, "ERR-AUTH-03", "유효하지 않은 토큰입니다.")
            null
        }

    @PostMapping("/api/v1/auth/browser-token")
    fun browserToken(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Any? =
        try {
            val pair = sessions.browserAccess(browsers.read(request), includeOnboarding = request.getHeader("Origin") == portalOrigin)
            response.setHeader("Cache-Control", "no-store")
            val data = mutableMapOf<String, Any>("accessToken" to pair.accessToken, "tokenType" to "Bearer", "expiresIn" to pair.expiresIn)
            pair.newMemberId?.let { data["newMemberId"] = it }
            mapOf("data" to data)
        } catch (_: org.springframework.transaction.TransactionException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        } catch (_: DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        } catch (_: BadCredentialsException) {
            browsers.clear(response)
            errors.write(response, 401, "ERR-AUTH-03", "유효하지 않은 세션입니다.")
            null
        }

    @PostMapping("/api/v1/auth/logout")
    fun logout(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        try {
            sessions.logoutBrowser(browsers.read(request))
            val token = cookies.read(request)
            if (token != null) sessions.logout(token)
        } catch (_: org.springframework.transaction.TransactionException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            return
        } catch (_: DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "로그아웃을 완료하지 못했습니다. 다시 시도해 주세요.")
            return
        } catch (_: BadCredentialsException) {
            // 형식이 잘못된 쿠키도 브라우저에서는 제거합니다.
        }
        cookies.clear(response)
        response.setHeader("Cache-Control", "no-store")
        response.status = 204
    }
}
