package kr.co.gscode.deployment.global.auth

import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.common.auth.TestPlatformJwts
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.security.oauth2.jwt.JwtException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeploymentInternalTokenDecoderTest {
    private val jwt =
        PlatformJwtVerifierProperties(
            issuer = TestPlatformJwts.ISSUER,
            audience = TestPlatformJwts.AUDIENCE,
            publicKeyLocation = TestPlatformJwts.publicKeyLocation,
        )

    private fun decoder(currentToken: String) =
        DeploymentInternalTokenDecoder(jwt, DeploymentInternalTokenProperties(currentToken), DefaultResourceLoader())

    @Test
    fun `Secret의 JWT와 일치하고 클레임이 유효할 때만 통과한다`() {
        val token = DeploymentInternalSecurityTest.serviceToken()
        assertEquals("ops-backend", decoder(token).decode(token).subject)
        assertFailsWith<JwtException> { decoder("").decode(token) }
        assertFailsWith<JwtException> { decoder(DeploymentInternalSecurityTest.serviceToken()).decode(token) }
    }

    @Test
    fun `현재 Secret이어도 만료나 잘못된 서명 및 용도는 거절한다`() {
        val invalid =
            listOf(
                DeploymentInternalSecurityTest.serviceToken {
                    issuedAt(Instant.now().minusSeconds(60))
                    expiresAt(Instant.now().minusSeconds(1))
                },
                DeploymentInternalSecurityTest.serviceToken { issuer("https://other.example.invalid") },
                DeploymentInternalSecurityTest.serviceToken { audience(listOf("other")) },
                DeploymentInternalSecurityTest.serviceToken { subject("other-caller") },
                DeploymentInternalSecurityTest.serviceToken { claim("scope", "deployment:internal extra") },
                DeploymentInternalSecurityTest.serviceToken { claim("token_use", "access") },
                DeploymentInternalSecurityTest.serviceToken().let { it.substringBeforeLast('.') + ".AAAA" },
            )
        for (token in invalid) {
            assertFailsWith<JwtException> { decoder(token).decode(token) }
        }
    }
}
