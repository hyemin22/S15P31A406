package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.auth.oidc.OidcLoginClaims
import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.oidc.OidcRegistrationProperties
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
    private fun registration(issuer: String) =
        OidcRegistrationProperties(issuerUri = issuer, clientId = "synthetic", clientSecret = "synthetic")

    private fun properties(fallback: Boolean) =
        OidcProperties(
            redirectBaseUrl = TestOidc.BASE_URL,
            localEmployeeNumberFallback = fallback,
            corp = registration(TestOidc.CORP_ISSUER),
            dev = registration(TestOidc.ISSUER),
        )

    private fun user(
        oid: String = TestOidc.OID,
        employee: Any? = null,
        tenant: String = TestOidc.TENANT,
    ): DefaultOidcUser {
        val claims =
            mutableMapOf<String, Any>(
                "sub" to "synthetic-pairwise-sub",
                "oid" to oid,
                "tid" to tenant,
                "name" to "Synthetic User",
                "email" to "synthetic@example.invalid",
            )
        employee?.let { claims["employeeNo"] = it }
        return DefaultOidcUser(emptyList(), OidcIdToken("synthetic", Instant.now(), Instant.now().plusSeconds(60), claims))
    }

    @Test
    fun memberSubjectIsTenantAndObjectIdOfTheRegistration() {
        val dev = OidcLoginClaims.read(user(TestOidc.OID.uppercase(), "synthetic-001"), properties(false), IdentityProvider.DEV)
        assertEquals("${TestOidc.TENANT}:${TestOidc.OID}", dev.subject)
        val corp =
            OidcLoginClaims.read(user(employee = "synthetic-001", tenant = TestOidc.CORP_TENANT), properties(false), IdentityProvider.CORP)
        assertEquals("${TestOidc.CORP_TENANT}:${TestOidc.OID}", corp.subject)
        // 다른 등록 정보의 테넌트 토큰과 GUID가 아닌 oid는 거절합니다.
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(user(employee = "synthetic-001"), properties(false), IdentityProvider.CORP)
        }
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(user(employee = "synthetic-001", tenant = TestOidc.CORP_TENANT), properties(false), IdentityProvider.DEV)
        }
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(user("tenant:spoofed", "synthetic-001"), properties(false), IdentityProvider.DEV)
        }
    }

    @Test
    fun missingEmployeeNumberUsesStableDistinctLocalValuesOnlyForDevTenantWhenEnabled() {
        assertFailsWith<OAuth2AuthenticationException> { OidcLoginClaims.read(user(), properties(false), IdentityProvider.DEV) }
        val first = OidcLoginClaims.read(user(), properties(true), IdentityProvider.DEV).employeeNo
        assertTrue(first.startsWith("local-") && first.length <= 50)
        assertEquals(first, OidcLoginClaims.read(user(), properties(true), IdentityProvider.DEV).employeeNo)
        val another = "00000000-0000-4000-8000-000000000004"
        assertNotEquals(first, OidcLoginClaims.read(user(another), properties(true), IdentityProvider.DEV).employeeNo)
        assertEquals(
            "synthetic-001",
            OidcLoginClaims.read(user(employee = "synthetic-001"), properties(true), IdentityProvider.DEV).employeeNo,
        )
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(
                user(employee = 123),
                properties(true),
                IdentityProvider.DEV,
            )
        }
        // 회사 계정은 임시 사번을 켜도 사번이 없으면 거절합니다.
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(user(tenant = TestOidc.CORP_TENANT), properties(true), IdentityProvider.CORP)
        }
    }

    @Test
    fun temporaryNumbersAreForbiddenOutsideLocalProfileSoProdRejectsMissingNumbers() {
        val browser = AuthProperties(listOf("https://gscode.localhost:5173"), "https://gscode.localhost:5173/auth/callback")
        val local =
            MockEnvironment()
                .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                .apply { setActiveProfiles("local") }
        AuthEnvironmentConfiguration(local, browser, properties(true))
        for (profile in listOf("dev", "prod", "test")) {
            val environment =
                MockEnvironment()
                    .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                    .apply { setActiveProfiles(profile) }
            assertFailsWith<IllegalArgumentException> { AuthEnvironmentConfiguration(environment, browser, properties(true)) }
        }
        // 운영 프로필은 임시 사번 없이만 뜨고, 그 설정에서는 사번이 없는 개발용·회사 계정 모두 로그인하지 못합니다.
        val prod =
            MockEnvironment()
                .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                .apply { setActiveProfiles("prod") }
        AuthEnvironmentConfiguration(prod, browser, properties(false))
        assertFailsWith<OAuth2AuthenticationException> { OidcLoginClaims.read(user(), properties(false), IdentityProvider.DEV) }
        assertFailsWith<OAuth2AuthenticationException> {
            OidcLoginClaims.read(user(tenant = TestOidc.CORP_TENANT), properties(false), IdentityProvider.CORP)
        }
    }
}
