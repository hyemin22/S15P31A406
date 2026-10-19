package kr.co.gscode.auth.security

import kr.co.gscode.auth.saml.SamlProperties
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

@Component
class AuthEnvironmentConfiguration(
    environment: Environment,
    browser: AuthProperties,
    saml: SamlProperties,
) {
    init {
        val profiles = environment.activeProfiles.toSet().intersect(setOf("local", "dev", "prod"))
        require(profiles.size <= 1) { "local, dev, prod 프로필을 함께 활성화할 수 없습니다." }
        require(browser.secureCookie) { "인증 환경에서는 Secure 리프레시 쿠키가 필요합니다." }
        require(environment.getProperty("server.servlet.session.cookie.secure", Boolean::class.java, true))
        require(environment.getProperty("server.servlet.session.cookie.http-only", Boolean::class.java, true))
        require(environment.getProperty("server.servlet.session.cookie.same-site", "none").equals("none", ignoreCase = true)) {
            "SAML 응답을 받으려면 세션 쿠키는 SameSite=None이어야 합니다."
        }
        if (profiles.any { it == "dev" || it == "prod" }) {
            require(saml.enabled) { "dev/prod에서는 실제 SAML 설정을 활성화해야 합니다." }
        }
    }
}
