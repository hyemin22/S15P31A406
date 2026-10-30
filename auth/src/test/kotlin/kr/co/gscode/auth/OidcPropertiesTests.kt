package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.oidc.OidcRegistrationProperties
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class OidcPropertiesTests {
    private fun registration(
        issuer: String = TestOidc.ISSUER,
        enabled: Boolean = true,
        clientId: String = "synthetic",
        secret: String = "never-print-this-secret",
    ) = OidcRegistrationProperties(enabled = enabled, issuerUri = issuer, clientId = clientId, clientSecret = secret)

    private fun properties(
        corp: OidcRegistrationProperties = OidcRegistrationProperties(),
        dev: OidcRegistrationProperties = registration(),
        base: String = TestOidc.BASE_URL,
    ) = OidcProperties(redirectBaseUrl = base, corp = corp, dev = dev)

    @Test
    fun bothTenantsUseTheirOwnCallbackAndHideSecrets() {
        val properties = properties(corp = registration(TestOidc.CORP_ISSUER))
        assertEquals(listOf(IdentityProvider.CORP, IdentityProvider.DEV), properties.providers)
        assertEquals(TestOidc.CORP_TENANT, properties.corp.tenantId)
        assertEquals(TestOidc.TENANT, properties.dev.tenantId)
        assertEquals("https://localhost/login/oauth2/code/entra-corp", properties.redirectUri(IdentityProvider.CORP))
        assertEquals("https://localhost/login/oauth2/code/entra-dev", properties.redirectUri(IdentityProvider.DEV))
        assertFalse(properties.toString().contains("never-print-this-secret"))
        assertFalse(properties.dev.toString().contains("never-print-this-secret"))
    }

    @Test
    fun localCorpCallbackChangesOnlyTheCompanyRedirectUri() {
        val properties =
            OidcProperties(
                redirectBaseUrl = TestOidc.BASE_URL,
                localCorpCallbackEnabled = true,
                corp = registration(TestOidc.CORP_ISSUER),
                dev = registration(),
            )
        assertEquals("http://localhost:3000/auth/callback", properties.redirectUri(IdentityProvider.CORP))
        assertEquals("https://localhost/login/oauth2/code/entra-dev", properties.redirectUri(IdentityProvider.DEV))
    }

    @Test
    fun corpWithoutValuesAndDisabledDevAreOff() {
        assertEquals(listOf(IdentityProvider.DEV), properties().providers)
        // 개발용을 끄면 값이 남아 있어도 쓰지 않습니다.
        val corpOnly = properties(corp = registration(TestOidc.CORP_ISSUER), dev = registration(enabled = false))
        assertEquals(listOf(IdentityProvider.CORP), corpOnly.providers)
        val none = OidcProperties(dev = registration(enabled = false))
        assertFalse(none.enabled)
        // 아무것도 켜지 않으면 콜백 주소를 확인하지 않습니다.
        assertFalse(OidcProperties().enabled)
    }

    @Test
    fun memberSubjectTenantMapsToEnabledProvider() {
        val properties = properties(corp = registration(TestOidc.CORP_ISSUER))
        assertEquals(IdentityProvider.CORP, properties.identityProviderOf("${TestOidc.CORP_TENANT.uppercase()}:${TestOidc.OID}"))
        assertEquals(IdentityProvider.DEV, properties.identityProviderOf("${TestOidc.TENANT}:${TestOidc.OID}"))
        assertNull(properties.identityProviderOf(TestOidc.OID))
        assertNull(properties.identityProviderOf("00000000-0000-4000-8000-000000000099:${TestOidc.OID}"))
        assertNull(properties().identityProviderOf("${TestOidc.CORP_TENANT}:${TestOidc.OID}"))
    }

    @Test
    fun partialValuesSharedTenantAndUntrustedAddressesAreRejected() {
        assertFailsWith<IllegalArgumentException> { properties(dev = registration(clientId = "")) }
        assertFailsWith<IllegalArgumentException> { properties(dev = registration(secret = "")) }
        assertFailsWith<IllegalArgumentException> { properties(corp = registration(issuer = "")) }
        assertFailsWith<IllegalArgumentException> { properties(corp = registration(TestOidc.ISSUER)) }
        for (issuer in listOf(
            "http://login.microsoftonline.com/${TestOidc.TENANT}/v2.0",
            "https://login.microsoftonline.com/common/v2.0",
            "https://login.microsoftonline.com/organizations/v2.0",
            "https://evil.example.invalid/${TestOidc.TENANT}/v2.0",
        )) {
            assertFailsWith<IllegalArgumentException> { properties(dev = registration(issuer)) }
            assertFailsWith<IllegalArgumentException> { properties(corp = registration(issuer)) }
        }
        for (base in listOf(
            "",
            "http://auth.gscode.localhost",
            "https://auth.gscode.localhost/login",
            "https://auth.gscode.localhost?next=evil",
            "https://user@auth.gscode.localhost",
        )) {
            assertFailsWith<IllegalArgumentException> { properties(base = base) }
        }
        assertFailsWith<IllegalArgumentException> {
            properties(
                dev = OidcRegistrationProperties(issuerUri = TestOidc.ISSUER, clientId = "a", clientSecret = "b", emailClaim = "bad claim"),
            )
        }
    }
}
