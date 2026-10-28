package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.OidcLoginClaims
import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.security.AuthEnvironmentConfiguration
import kr.co.gscode.auth.session.config.AuthProperties
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class OidcTemporaryEmployeeNumberTests {
    private fun properties(fallback: Boolean) =
        OidcProperties(
            issuerUri = TestOidc.ISSUER,
            localEmployeeNumberFallback = fallback,
        )

    private fun user(
        subject: String = "synthetic-subject",
        employee: Any? = null,
    ): DefaultOidcUser {
        val claims =
            mutableMapOf<String, Any>(
                "sub" to subject,
                "oid" to subject,
                "tid" to TestOidc.TENANT,
                "name" to "Synthetic User",
                "email" to "synthetic@example.invalid",
            )
        employee?.let { claims["employeeNo"] = it }
        return DefaultOidcUser(emptyList(), OidcIdToken("synthetic", Instant.now(), Instant.now().plusSeconds(60), claims))
    }

    @Test
    fun missingEmployeeNumberUsesStableDistinctLocalValuesOnlyWhenEnabled() {
        assertFailsWith<OAuth2AuthenticationException> { OidcLoginClaims.read(user(), properties(false)) }
        val first = OidcLoginClaims.read(user(), properties(true)).employeeNo
        assertTrue(first.startsWith("local-") && first.length <= 50)
        assertEquals(first, OidcLoginClaims.read(user(), properties(true)).employeeNo)
        assertNotEquals(first, OidcLoginClaims.read(user("another-subject"), properties(true)).employeeNo)
        assertEquals("synthetic-001", OidcLoginClaims.read(user(employee = "synthetic-001"), properties(true)).employeeNo)
        assertFailsWith<OAuth2AuthenticationException> { OidcLoginClaims.read(user(employee = 123), properties(true)) }
    }

    @Test
    fun temporaryNumbersAreForbiddenOutsideLocalProfile() {
        val browser = AuthProperties(listOf("https://gscode.localhost:5173"), "https://gscode.localhost:5173/auth/callback")
        val local =
            MockEnvironment()
                .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                .apply { setActiveProfiles("local") }
        AuthEnvironmentConfiguration(local, browser, properties(true))
        for (profile in listOf("dev", "prod", "test")) {
            val environment = MockEnvironment().apply { setActiveProfiles(profile) }
            assertFailsWith<IllegalArgumentException> { AuthEnvironmentConfiguration(environment, browser, properties(true)) }
        }
    }
}
