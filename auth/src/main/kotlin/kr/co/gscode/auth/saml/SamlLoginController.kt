package kr.co.gscode.auth.saml

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.security.SecurityErrors
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@EnableConfigurationProperties(SamlProperties::class)
class SamlLoginController(
    private val properties: SamlProperties,
    private val errors: SecurityErrors,
) {
    @GetMapping("/api/v1/auth/sso/login")
    fun login(response: HttpServletResponse) {
        response.setHeader("Cache-Control", "no-store")
        if (!properties.enabled) {
            errors.write(response, 503, "ERR-AUTH-04", "SSO 연동 설정이 준비되지 않았습니다.")
            return
        }
        response.sendRedirect("/saml2/authenticate/azure")
    }
}
