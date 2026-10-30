package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.oidc.OidcRegistrationProperties
import kr.co.gscode.auth.security.AuthEnvironmentConfiguration
import kr.co.gscode.auth.session.config.AuthProperties
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import kotlin.test.assertFailsWith

class OidcIdentityClaimsTests {
    @Test
    fun localCorpRelayIsForbiddenOutsideLocalAndDoesNotRelaxCookieRequirements() {
        val properties =
            OidcProperties(
                redirectBaseUrl = TestOidc.BASE_URL,
                localCorpCallbackEnabled = true,
                corp = OidcRegistrationProperties(issuerUri = TestOidc.CORP_ISSUER, clientId = "synthetic", clientSecret = "synthetic"),
            )
        val browser = AuthProperties(listOf("https://gscode.localhost:5173"), "https://gscode.localhost:5173/auth/callback")
        for (profile in listOf("local", "dev", "prod", "test")) {
            val environment =
                MockEnvironment()
                    .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                    .apply { setActiveProfiles(profile) }
            if (profile == "local") {
                AuthEnvironmentConfiguration(environment, browser, properties)
                environment.withProperty("server.servlet.session.cookie.secure", "false")
            }
            assertFailsWith<IllegalArgumentException> { AuthEnvironmentConfiguration(environment, browser, properties) }
        }
    }
}
