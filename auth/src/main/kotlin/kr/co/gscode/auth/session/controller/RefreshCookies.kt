package kr.co.gscode.auth.session.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.service.BrowserLoginGrant
import kr.co.gscode.auth.session.service.RefreshGrant
import org.springframework.http.ResponseCookie
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

@Component
class RefreshCookies(
    private val properties: AuthProperties,
    private val clock: Clock,
    private val browsers: BrowserCookies,
) {
    private val name get() = if (properties.secureCookie) SECURE_NAME else NAME

    fun read(request: HttpServletRequest): String? {
        val matching = request.cookies.orEmpty().filter { it.name == name }
        if (matching.size > 1) throw BadCredentialsException("중복 인증 쿠키입니다.")
        return matching.singleOrNull()?.value
    }

    fun set(
        response: HttpServletResponse,
        grant: RefreshGrant,
    ) {
        response.addHeader(
            "Set-Cookie",
            cookie(
                grant.token,
                Duration.between(clock.instant(), grant.expiresAt).coerceAtLeast(Duration.ZERO),
            ),
        )
        grant.browserToken?.let { browsers.set(response, it, grant.expiresAt) }
    }

    fun set(
        response: HttpServletResponse,
        grant: BrowserLoginGrant,
    ) {
        if (grant.refresh != null) {
            set(response, grant.refresh)
        } else {
            browsers.set(response, grant.browserToken, grant.expiresAt)
        }
    }

    fun clear(response: HttpServletResponse) {
        response.addHeader("Set-Cookie", cookie("", Duration.ZERO))
        browsers.clear(response)
    }

    private fun cookie(
        value: String,
        age: Duration,
    ): String =
        ResponseCookie
            .from(name, value)
            .httpOnly(true)
            .secure(properties.secureCookie)
            .sameSite("Strict")
            // __Host-는 Secure, Path=/, Domain 미지정으로 형제 앱의 쿠키 덮어쓰기를 방지합니다.
            .path(if (properties.secureCookie) "/" else "/api/v1/auth")
            .maxAge(age)
            .build()
            .toString()

    companion object {
        const val SECURE_NAME = "__Host-gscode_refresh"
        const val NAME = "gscode_refresh"
    }
}
