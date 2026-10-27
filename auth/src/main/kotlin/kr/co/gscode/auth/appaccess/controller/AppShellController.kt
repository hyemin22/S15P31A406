package kr.co.gscode.auth.appaccess.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/**
 * 머리말에 보여 줄 값입니다. 같은 출처의 사용자 앱도 읽을 수 있으므로 토큰·회원 ID·이메일을 넣지 않습니다.
 * `environment`는 확인용 주소(`<도메인>.dev.<기본 도메인>`)면 DEV, 공개 주소면 PROD입니다.
 */
data class AppShellSession(
    val appName: String,
    val memberName: String,
    val role: String,
    val homeUrl: String,
    val environment: String,
)

/**
 * 앱 주소의 플랫폼 머리말(ADR 0024)이 같은 출처로 부르는 경로입니다. Envoy가 외부 인증 없이 이 두 경로만 인증 서버로 보내므로
 * 앱 요청과 같은 판정을 여기서 다시 합니다. 플랫폼 JWT를 내주지 않습니다.
 */
@RestController
@ConditionalOnProperty(name = ["auth.app-access.enabled"], havingValue = "true")
class AppShellController(
    private val access: AppAccessService,
    private val cookies: BrowserCookies,
    properties: AuthProperties,
) {
    private val homeUrl = URI(properties.successUrl).resolve("/").toASCIIString()

    @GetMapping("/_gscode/auth/session")
    fun session(request: HttpServletRequest): AppShellSession {
        val host = host(request)
        // 다른 출처의 페이지가 사용자의 쿠키로 이름을 읽지 못하게 합니다(fetch는 같은 출처면 Origin이 없거나 같음).
        request.getHeader("Origin")?.let { if (it != "https://" + host) throw AppAccessFailure(403) }
        val profile = access.shell(host, cookies.read(request))
        return AppShellSession(profile.appName, profile.memberName, profile.role.name, homeUrl, profile.environment.name)
    }

    @PostMapping("/_gscode/auth/logout")
    fun logout(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val host = host(request)
        if (request.getHeader("Origin") != "https://" + host) throw AppAccessFailure(403)
        try {
            access.logout(host, cookies.read(request))
        } catch (_: BadCredentialsException) {
            // 형식이 잘못되었거나 겹친 쿠키도 브라우저에서는 지웁니다.
        }
        cookies.clear(response)
        response.status = 204
    }

    private fun host(request: HttpServletRequest): String =
        request.getHeader("Host")?.takeIf { it.isNotBlank() && ':' !in it && ',' !in it } ?: throw AppAccessFailure(404)
}
