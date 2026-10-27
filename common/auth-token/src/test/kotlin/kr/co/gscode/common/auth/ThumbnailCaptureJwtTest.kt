package kr.co.gscode.common.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ThumbnailCaptureJwtTest {
    private val key = "k".repeat(48)
    private val now = Instant.parse("2026-10-27T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun `발급한 토큰은 10분 동안 앱과 확인용 호스트를 돌려준다`() {
        val token = ThumbnailCaptureJwt.issue(key, 7, "sales.dev.gscode.co.kr", clock)

        assertEquals(ThumbnailCaptureClaims(7, "sales.dev.gscode.co.kr"), ThumbnailCaptureJwt.verify(key, token, clock))
        assertEquals(
            ThumbnailCaptureClaims(7, "sales.dev.gscode.co.kr"),
            ThumbnailCaptureJwt.verify(key, token, Clock.offset(clock, Duration.ofMinutes(9))),
        )
        assertFailsWith<InvalidThumbnailCaptureTokenException> {
            ThumbnailCaptureJwt.verify(key, token, Clock.offset(clock, Duration.ofMinutes(10)))
        }
    }

    @Test
    fun `다른 키, 고친 토큰, 다른 형식은 거절한다`() {
        val token = ThumbnailCaptureJwt.issue(key, 7, "sales.dev.gscode.co.kr", clock)

        assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify("x".repeat(48), token, clock) }
        assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify(key, token.dropLast(2) + "AA", clock) }
        assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify(key, "not-a-jwt", clock) }
        // 서명하지 않은 토큰(alg none)
        val unsigned = "eyJhbGciOiJub25lIn0." + token.split('.')[1] + "."
        assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify(key, unsigned, clock) }
    }

    @Test
    fun `용도·대상·유효기간이 촬영 토큰과 다르면 같은 키로 서명해도 거절한다`() {
        val cases =
            listOf<JWTClaimsSet.Builder.() -> Unit>(
                { claim("token_use", "instrumentation") },
                { audience("gscode-app-access") },
                { issuer("someone") },
                { expirationTime(Date.from(now.plus(Duration.ofHours(1)))) },
                { issueTime(Date.from(now.plusSeconds(5))) },
                { claim("app_id", "7") },
                { claim("host", null) },
            )
        for (change in cases) {
            assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify(key, sign(change), clock) }
        }
    }

    @Test
    fun `짧거나 공백이 있는 비밀키는 쓰지 않는다`() {
        assertFailsWith<IllegalArgumentException> { ThumbnailCaptureJwt.issue("short", 7, "a.dev.gscode.co.kr", clock) }
        assertFailsWith<IllegalArgumentException> { ThumbnailCaptureJwt.requireValidKey("k".repeat(40) + "\n") }
        assertFailsWith<InvalidThumbnailCaptureTokenException> { ThumbnailCaptureJwt.verify("short", "a.b.c", clock) }
    }

    private fun sign(change: JWTClaimsSet.Builder.() -> Unit): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(ThumbnailCaptureJwt.ISSUER)
                .audience(ThumbnailCaptureJwt.AUDIENCE)
                .subject(ThumbnailCaptureJwt.SUBJECT)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(ThumbnailCaptureJwt.TIME_TO_LIVE)))
                .jwtID(UUID.randomUUID().toString())
                .claim("token_use", ThumbnailCaptureJwt.TOKEN_USE)
                .claim("app_id", 7)
                .claim("host", "sales.dev.gscode.co.kr")
                .apply(change)
                .build()
        return SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims).apply { sign(MACSigner(key.toByteArray())) }.serialize()
    }
}
