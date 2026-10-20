package kr.co.gscode.auth

import kr.co.gscode.auth.security.PlatformAuthorization
import org.junit.jupiter.api.Test
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformAuthorizationTests {
    private val policy = PlatformAuthorization()

    @Test
    fun rolesGrantOnlyTheirAgreedCapabilities() {
        for (role in listOf("DEVELOPER", "REVIEWER", "ADMIN")) {
            val auth = UsernamePasswordAuthenticationToken.authenticated("user", null, listOf(SimpleGrantedAuthority("ROLE_" + role)))
            assertTrue(policy.canUsePlatform(auth))
            if (role == "DEVELOPER") assertFalse(policy.canReview(auth)) else assertTrue(policy.canReview(auth))
            if (role == "ADMIN") assertTrue(policy.isAdmin(auth)) else assertFalse(policy.isAdmin(auth))
        }
    }

    @Test
    fun missingUnverifiedAndUnknownRolesNeverGrantPermissions() {
        val unverified = UsernamePasswordAuthenticationToken.unauthenticated("user", null)
        val unknown = UsernamePasswordAuthenticationToken.authenticated("user", null, listOf(SimpleGrantedAuthority("ROLE_OWNER")))
        for (auth in listOf(null, unverified, unknown)) {
            assertFalse(policy.canUsePlatform(auth))
            assertFalse(policy.canReview(auth))
            assertFalse(policy.isAdmin(auth))
        }
    }
}
