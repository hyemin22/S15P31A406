package kr.co.gscode.auth.security

import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

@Component
class AuthEnvironmentConfiguration(
    environment: Environment,
    browser: AuthProperties,
    oidc: OidcProperties,
) {
    init {
        val profiles = environment.activeProfiles.toSet().intersect(setOf("local", "dev", "prod"))
        require(profiles.size <= 1) { "local, dev, prod 프로필을 함께 활성화할 수 없습니다." }
        require(!oidc.localCorpCallbackEnabled || profiles == setOf("local")) {
            "localhost:3000 회사 콜백 중계는 local 프로필에서만 사용할 수 있습니다."
        }
        require(browser.secureCookie) { "인증 환경에서는 Secure 리프레시 쿠키가 필요합니다." }
        if (profiles.any { it == "dev" || it == "prod" }) {
            require(oidc.enabled) { "dev/prod에서는 실제 OIDC 설정을 활성화해야 합니다." }
        }
    }
}
