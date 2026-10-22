package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.PlatformClaims
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.common.auth.TestPlatformJwts
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.security.oauth2.jwt.BadJwtException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 지표 수집 토큰 검증 규칙(S15P31A406-178)을 확인합니다. 등록 토큰은 검사할 토큰과 같게 두어 서명·클레임 검사까지 가게 합니다. */
class MetricsTargetsTokenDecoderTest {
    @Test
    fun `등록한 계측 토큰을 받는다`() {
        val token = TestMetricsTargetsTokens.token()

        assertEquals("prometheus", decoder(token).decode(token).subject)
    }

    @Test
    fun `scope가 목록이어도 받는다`() {
        val token = TestMetricsTargetsTokens.token { claim("scope", listOf("app:metrics:read", MetricsTargetsTokenDecoder.SCOPE)) }

        assertEquals("prometheus", decoder(token).decode(token).subject)
    }

    @Test
    fun `등록한 토큰과 다르면 만료 전이어도 거절한다`() {
        val rotatedOut = TestMetricsTargetsTokens.token()

        assertFailsWith<BadJwtException> { decoder(TestMetricsTargetsTokens.token()).decode(rotatedOut) }
    }

    @Test
    fun `aud·scope·token_use·발급자가 다르면 거절한다`() {
        val tokens =
            mapOf(
                "aud" to TestMetricsTargetsTokens.token { audience(listOf("gscode-app-access")) },
                "scope" to TestMetricsTargetsTokens.token { claim("scope", "app:metrics:read") },
                "scope 없음" to TestMetricsTargetsTokens.token { claims { it.remove("scope") } },
                "token_use" to TestMetricsTargetsTokens.token { claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_ACCESS) },
                "발급자" to TestMetricsTargetsTokens.token { issuer("https://other.test.gscode") },
            )

        tokens.forEach { (case, token) ->
            assertFailsWith<BadJwtException>(case) { decoder(token).decode(token) }
        }
    }

    @Test
    fun `만료됐거나 서명이 틀리면 거절한다`() {
        val now = Instant.now()
        val expired =
            TestMetricsTargetsTokens.token {
                issuedAt(now.minusSeconds(120))
                expiresAt(now.minusSeconds(60))
            }
        val (header, payload) = TestMetricsTargetsTokens.token().split(".")
        val otherSignature = TestMetricsTargetsTokens.token { claim("x", 1) }.split(".")[2]
        val forged = "$header.$payload.$otherSignature"

        assertFailsWith<BadJwtException>("만료") { decoder(expired).decode(expired) }
        assertFailsWith<BadJwtException>("서명") { decoder(forged).decode(forged) }
    }

    @Test
    fun `공개키나 등록 토큰을 설정하지 않으면 모두 거절한다`() {
        val token = TestMetricsTargetsTokens.token()

        assertFailsWith<BadJwtException>("등록 토큰 없음") { decoder("").decode(token) }
        assertFailsWith<BadJwtException>("공개키 없음") { decoder(token, publicKeyLocation = "").decode(token) }
    }

    private fun decoder(
        registered: String,
        publicKeyLocation: String = TestPlatformJwts.publicKeyLocation,
    ) = MetricsTargetsTokenDecoder(
        PlatformJwtVerifierProperties(issuer = TestPlatformJwts.ISSUER, publicKeyLocation = publicKeyLocation),
        MetricsTargetsProperties(targetsToken = registered),
        DefaultResourceLoader(),
    )
}
