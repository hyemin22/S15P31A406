package kr.co.gscode.common.auth

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlatformJwtTest {
    private val decoder = PlatformJwt.decoder(TestPlatformJwts.publicKey, TestPlatformJwts.ISSUER, TestPlatformJwts.AUDIENCE)

    @Test
    fun `인증 서버 형식의 액세스 토큰에서 회원 ID와 역할을 읽는다`() {
        val jwt = decoder.decode(TestPlatformJwts.accessToken(7, setOf(PlatformRole.DEVELOPER, PlatformRole.ADMIN)))

        val principal = PlatformPrincipal.from(jwt)

        assertEquals(7, principal.memberId)
        assertEquals(setOf(PlatformRole.DEVELOPER, PlatformRole.ADMIN), principal.roles)
        assertTrue(principal.hasRole(PlatformRole.ADMIN))
    }

    @Test
    fun `roles 클레임을 ROLE_ 권한으로 바꾼다`() {
        val jwt = decoder.decode(TestPlatformJwts.accessToken(7, setOf(PlatformRole.REVIEWER)))

        val authorities =
            PlatformJwt
                .authenticationConverter()
                .convert(jwt)
                ?.authorities
                ?.mapNotNull { it.authority }
                .orEmpty()

        // Spring Security 7은 인증 방식을 나타내는 FACTOR_BEARER 권한도 함께 넣습니다.
        assertEquals(listOf("ROLE_REVIEWER"), authorities.filter { it.startsWith("ROLE_") })
    }

    @Test
    fun `발급자·대상·용도·필수 클레임·역할이 틀리거나 만료된 토큰은 거부한다`() {
        val invalidTokens =
            listOf(
                TestPlatformJwts.accessToken(7) { issuer("https://other-issuer") },
                TestPlatformJwts.accessToken(7) { audience(listOf("other-audience")) },
                TestPlatformJwts.accessToken(7) { claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_REFRESH) },
                TestPlatformJwts.accessToken(7) { claims { it.remove(PlatformClaims.SESSION_ID) } },
                TestPlatformJwts.accessToken(7) { claim(PlatformClaims.ROLES, listOf("OWNER")) },
                TestPlatformJwts.accessToken(7) { claim(PlatformClaims.ROLES, emptyList<String>()) },
                TestPlatformJwts.accessToken(7) { subject("not-a-number") },
                TestPlatformJwts.accessToken(7) { id("not-a-uuid") },
                TestPlatformJwts.accessToken(7) {
                    issuedAt(Instant.now().minus(Duration.ofMinutes(20)))
                    expiresAt(Instant.now().minus(Duration.ofMinutes(5)))
                },
            )

        invalidTokens.forEachIndexed { index, token ->
            assertFailsWith<JwtException>("거부해야 할 토큰 #$index") { decoder.decode(token) }
        }
    }

    @Test
    fun `더 받을 대상을 넣으면 그 대상의 토큰도 받고, 넣지 않은 디코더는 거부한다`() {
        val mcpToken = TestPlatformJwts.accessToken(7) { audience(listOf(MCP_RESOURCE)) }
        val withMcp =
            PlatformJwt.decoder(
                TestPlatformJwts.publicKey,
                TestPlatformJwts.ISSUER,
                TestPlatformJwts.AUDIENCE,
                additionalAudiences = listOf(MCP_RESOURCE, ""),
            )

        assertEquals(listOf(MCP_RESOURCE), withMcp.decode(mcpToken).audience)
        assertEquals(7, PlatformPrincipal.from(withMcp.decode(TestPlatformJwts.accessToken(7))).memberId)
        assertFailsWith<JwtException> { decoder.decode(mcpToken) }
        assertFailsWith<JwtException> { withMcp.decode(TestPlatformJwts.accessToken(7) { audience(listOf("")) }) }
    }

    @Test
    fun `다른 키로 서명한 토큰은 거부한다`() {
        val otherKey =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().let {
                RSAKey.Builder(it.public as RSAPublicKey).privateKey(it.private as RSAPrivateKey).build()
            }
        val now = Instant.now()
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(TestPlatformJwts.ISSUER)
                .subject("7")
                .audience(listOf(TestPlatformJwts.AUDIENCE))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .id(UUID.randomUUID().toString())
                .claim(PlatformClaims.SESSION_ID, UUID.randomUUID().toString())
                .claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_ACCESS)
                .claim(PlatformClaims.ROLES, listOf("DEVELOPER"))
                .build()
        val forged =
            NimbusJwtEncoder(ImmutableJWKSet(JWKSet(otherKey)))
                .encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
                .tokenValue

        assertFailsWith<JwtException> { decoder.decode(forged) }
    }

    @Test
    fun `PEM 공개키를 읽고 짧은 키는 거부한다`() {
        val loaded =
            PlatformJwt.readPublicKey(DefaultResourceLoader().getResource(TestPlatformJwts.publicKeyLocation).inputStream)
        assertEquals(TestPlatformJwts.publicKey, loaded)

        val shortKey =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(1024) }
                .generateKeyPair()
                .public
        val pem =
            "-----BEGIN PUBLIC KEY-----\n" +
                java.util.Base64
                    .getMimeEncoder()
                    .encodeToString(shortKey.encoded) +
                "\n-----END PUBLIC KEY-----\n"
        assertFailsWith<IllegalArgumentException> { PlatformJwt.readPublicKey(pem.byteInputStream()) }
    }

    private companion object {
        const val MCP_RESOURCE = "https://deploy.example.com/mcp"
    }
}
