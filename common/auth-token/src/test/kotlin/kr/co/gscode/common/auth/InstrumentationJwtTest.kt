package kr.co.gscode.common.auth

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class InstrumentationJwtTest {
    private val now = Instant.parse("2026-10-22T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val key = signingKey()
    private val issuer = "https://auth.example.invalid"

    private fun signingKey(): RSAKey =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().let {
            RSAKey.Builder(it.public as RSAPublicKey).privateKey(it.private as RSAPrivateKey).build()
        }

    private fun token(
        purpose: InstrumentationPurpose,
        signingKey: RSAKey = key,
        customize: JwtClaimsSet.Builder.() -> Unit = {},
    ): String {
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(issuer)
                .subject(purpose.subject)
                .audience(listOf(purpose.audience))
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofDays(90)))
                .id(UUID.randomUUID().toString())
                .claim("token_use", InstrumentationJwt.TOKEN_USE)
                .claim("scope", purpose.scope)
                .apply(customize)
                .build()
        return NimbusJwtEncoder(ImmutableJWKSet(JWKSet(signingKey)))
            .encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
            .tokenValue
    }

    @Test
    fun everyPurposeHasDistinctClaimsAndCannotBeUsedForAnotherPurposeOrAsUserToken() {
        for (purpose in InstrumentationPurpose.entries) {
            val value = token(purpose)
            val decoder = InstrumentationJwt.decoder(key.toRSAPublicKey(), issuer, purpose, clock)
            assertEquals(purpose.scope, InstrumentationJwt.authenticate(decoder, value, value).getClaimAsString("scope"))
            for (other in InstrumentationPurpose.entries.filter { it != purpose }) {
                assertFailsWith<JwtException> { decoder.decode(token(other)) }
            }
            assertFailsWith<JwtException> { PlatformJwt.decoder(key.toRSAPublicKey(), issuer, purpose.audience).decode(value) }
        }
    }

    @Test
    fun wrongSignatureIssuerClaimsMissingDatesAndFutureDatesAreRejected() {
        val purpose = InstrumentationPurpose.HEALTH_CHECK
        val decoder = InstrumentationJwt.decoder(key.toRSAPublicKey(), issuer, purpose, clock)
        val invalid =
            listOf(
                token(purpose, signingKey()),
                token(purpose) { issuer("https://other.example.invalid") },
                token(purpose) { audience(listOf("other")) },
                token(purpose) { audience(listOf(purpose.audience, "another-audience")) },
                token(purpose) { subject("another-caller") },
                token(purpose) { claim("scope", purpose.scope + " metrics:targets:read") },
                token(purpose) { claim("token_use", "access") },
                token(purpose) { claim("scope", listOf(purpose.scope)) },
                token(purpose) { id("invalid") },
                token(purpose) { claims { it.remove("exp") } },
                token(purpose) { claims { it.remove("iat") } },
                token(purpose) { issuedAt(now.plusSeconds(1)) },
                token(purpose) { notBefore(now.plusSeconds(1)) },
                token(purpose) { expiresAt(now.plus(Duration.ofDays(366))) },
            )
        invalid.forEachIndexed { index, value -> assertFailsWith<JwtException>("잘못된 토큰 #$index") { decoder.decode(value) } }
    }

    @Test
    fun expiryIsEnforcedAtBoundaryAndRotatedOrUnconfiguredSecretsAreRejected() {
        val purpose = InstrumentationPurpose.METRICS_TARGETS
        val value = token(purpose)
        val decoder = InstrumentationJwt.decoder(key.toRSAPublicKey(), issuer, purpose, clock)
        assertFailsWith<JwtException> { InstrumentationJwt.authenticate(decoder, value, "") }
        assertFailsWith<JwtException> { InstrumentationJwt.authenticate(decoder, value, token(purpose)) }
        val expired =
            InstrumentationJwt.decoder(
                key.toRSAPublicKey(),
                issuer,
                purpose,
                Clock.fixed(now.plus(Duration.ofDays(90)), ZoneOffset.UTC),
            )
        assertFailsWith<JwtException> { InstrumentationJwt.authenticate(expired, value, value) }
    }
}
