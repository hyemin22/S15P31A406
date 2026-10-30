package kr.co.gscode.auth

import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.auth.oidc.OidcLoginClaims
import kr.co.gscode.auth.oidc.OidcProperties
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OidcCorpClaimsMappingTests {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OidcProperties::class)
    class Config

    private val context =
        ApplicationContextRunner()
            .withUserConfiguration(Config::class.java)
            .withPropertyValues(
                "auth.oidc.redirect-base-url=https://localhost:8082",
                "auth.oidc.corp.issuer-uri=" + TestOidc.CORP_ISSUER,
                "auth.oidc.corp.client-id=" + TestOidc.CORP_CLIENT_ID,
                "auth.oidc.corp.client-secret=" + TestOidc.SECRET,
            )

    private fun user(
        tenant: String = TestOidc.CORP_TENANT,
        oid: String = TestOidc.OID,
        displayName: String = "Synthetic Company User(TEST-001)/Synthetic Department",
    ): DefaultOidcUser =
        DefaultOidcUser(
            emptyList(),
            OidcIdToken(
                "synthetic-token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                mapOf(
                    "sub" to "synthetic-pairwise-sub",
                    "tid" to tenant,
                    "oid" to oid,
                    "name" to displayName,
                    "email" to "synthetic@example.invalid",
                    "preferred_username" to "synthetic@example.invalid",
                    "employeeNo" to "ignored-claim-value",
                ),
            ),
        )

    @Test
    fun companyProfileIsParsedOnlyFromTheVerifiedDisplayName() {
        context.run { application ->
            val properties = application.getBean(OidcProperties::class.java)
            val claims = OidcLoginClaims.read(user(), properties, IdentityProvider.CORP)
            assertEquals("${TestOidc.CORP_TENANT}:${TestOidc.OID}", claims.subject)
            assertEquals("Synthetic Company User", claims.name)
            assertEquals("synthetic@example.invalid", claims.email)
            assertEquals("TEST-001", claims.employeeNo)
            assertEquals("Synthetic Department", claims.department)
            assertFailsWith<OAuth2AuthenticationException> {
                OidcLoginClaims.read(user(tenant = TestOidc.TENANT), properties, IdentityProvider.CORP)
            }
            assertFailsWith<OAuth2AuthenticationException> {
                OidcLoginClaims.read(user(oid = "invalid-object-id"), properties, IdentityProvider.CORP)
            }
        }
    }

    @Test
    fun malformedOrOversizedProfileIsRejectedWithoutFallingBackToOtherClaims() {
        context.run { application ->
            val properties = application.getBean(OidcProperties::class.java)
            listOf(
                "Synthetic User",
                "(TEST-001)/Department",
                "User()/Department",
                "User(TEST-001)/",
                "User(TEST 001)/Department",
                "User(TEST-001)/ \t",
                "User\n(TEST-001)/Department",
                "User(TEST-001)/Department\nOther",
                "x".repeat(101) + "(TEST-001)/Department",
                "User(" + "1".repeat(51) + ")/Department",
                "User(TEST-001)/" + "x".repeat(101),
            ).forEach { displayName ->
                assertFailsWith<OAuth2AuthenticationException> {
                    OidcLoginClaims.read(user(displayName = displayName), properties, IdentityProvider.CORP)
                }
            }
        }
    }

    @Test
    fun devStudentNumberKeepsLeadingZerosAndUsesTheDepartmentFromEntra() {
        val properties =
            OidcProperties(
                redirectBaseUrl = TestOidc.BASE_URL,
                dev =
                    kr.co.gscode.auth.oidc.OidcRegistrationProperties(
                        issuerUri = TestOidc.ISSUER,
                        clientId = TestOidc.CLIENT_ID,
                        clientSecret = TestOidc.SECRET,
                    ),
            )
        val claims =
            OidcLoginClaims.read(
                user(tenant = TestOidc.TENANT, displayName = "Synthetic Student(00000000)/SSAFY 프로젝트"),
                properties,
                IdentityProvider.DEV,
            )
        assertEquals("Synthetic Student", claims.name)
        assertEquals("00000000", claims.employeeNo)
        assertEquals("SSAFY 프로젝트", claims.department)
    }
}
