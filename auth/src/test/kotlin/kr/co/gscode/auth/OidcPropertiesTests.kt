package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.OidcProperties
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class OidcPropertiesTests {
    @Test
    fun mutableAndAlternateMemberIdentifiersAreRejected() {
        for (claim in listOf("email", "preferred_username", "upn", "name", "sub")) {
            assertFailsWith<IllegalArgumentException> { OidcProperties(subjectClaim = claim) }
        }
        assertEquals("oid", OidcProperties().subjectClaim)
    }

    private fun properties(
        issuer: String = TestOidc.ISSUER,
        redirect: String = TestOidc.REDIRECT,
    ) = OidcProperties(
        enabled = true,
        issuerUri = issuer,
        clientId = "synthetic",
        clientSecret = "never-print-this-secret",
        redirectUri = redirect,
    )

    @Test
    fun tenantSpecificOidcConfigurationPreservesRegisteredCallbackAndHidesSecret() {
        val properties = properties()
        assertEquals(TestOidc.TENANT, properties.tenantId)
        assertEquals(TestOidc.CALLBACK_PATH, properties.callbackPath)
        assertFalse(properties.toString().contains("never-print-this-secret"))
    }

    @Test
    fun registeredDomainCallbackAndExistingCallbackPathsAreAccepted() {
        for (path in listOf("/login/oauth2/code/ent", "/api/v1/auth/sso/acs", "/api/v1/auth/sso/callback")) {
            assertEquals(path, properties(redirect = "https://auth.gscode.localhost$path").callbackPath)
        }
    }

    @Test
    fun missingConfigurationSharedTenantIssuerAndUntrustedCallbackAreRejected() {
        assertFailsWith<IllegalArgumentException> { OidcProperties(enabled = true) }
        for (issuer in listOf(
            "http://login.microsoftonline.com/${TestOidc.TENANT}/v2.0",
            "https://login.microsoftonline.com/common/v2.0",
            "https://evil.example.invalid/${TestOidc.TENANT}/v2.0",
        )) {
            assertFailsWith<IllegalArgumentException> { properties(issuer = issuer) }
        }
        for (redirect in listOf(
            "http://localhost/api/v1/auth/sso/acs",
            "https://localhost/api/v1/auth/sso/login",
            "https://localhost/api/v1/auth/sso/acs?next=evil",
            "https://auth.gscode.localhost/login/oauth2/code/unknown",
            "https://auth.gscode.localhost/login/oauth2/code/ent?next=evil",
        )) {
            assertFailsWith<IllegalArgumentException> { properties(redirect = redirect) }
        }
    }
}
