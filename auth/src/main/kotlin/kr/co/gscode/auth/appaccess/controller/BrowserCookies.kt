package kr.co.gscode.auth.appaccess.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.ResponseCookie
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class BrowserCookies(
    private val clock: Clock,
) {
    fun read(
        request: HttpServletRequest,
        name: String = NAME,
    ): String? {
        val cookies = request.cookies.orEmpty().filter { it.name == name }
        if (cookies.size > 1) throw BadCredentialsException("중복 인증 쿠키입니다.")
        return cookies.singleOrNull()?.value
    }

    fun set(
        response: HttpServletResponse,
        token: String,
        expiresAt: Instant,
    ) = write(response, NAME, token, Duration.between(clock.instant(), expiresAt).coerceAtLeast(Duration.ZERO))

    fun clear(response: HttpServletResponse) = write(response, NAME, "", Duration.ZERO)

    fun flow(
        response: HttpServletResponse,
        state: String,
        verifier: String,
    ) = write(response, FLOW_PREFIX + state, verifier, Duration.ofMinutes(5))

    fun clearFlow(
        response: HttpServletResponse,
        state: String,
    ) = write(response, FLOW_PREFIX + state, "", Duration.ZERO)

    private fun write(
        response: HttpServletResponse,
        name: String,
        value: String,
        age: Duration,
    ) {
        response.addHeader(
            "Set-Cookie",
            ResponseCookie
                .from(name, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(age)
                .build()
                .toString(),
        )
    }

    companion object {
        const val NAME = "__Host-gscode_browser"
        const val FLOW_PREFIX = "__Host-gscode_flow_"
    }
}
