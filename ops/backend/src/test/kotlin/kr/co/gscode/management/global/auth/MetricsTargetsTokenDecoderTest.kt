package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformClaims
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.common.auth.TestPlatformJwts
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.security.oauth2.jwt.BadJwtException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 지표 수집 토큰 검증(S15P31A406-178·196)이 공통 검증 코드(`InstrumentationJwt`, 용도 `METRICS_TARGETS`) 규칙대로인지 확인합니다.
 * 등록 토큰은 검사할 토큰과 같게 두어 서명·클레임 검사까지 가게 합니다.
 */
class MetricsTargetsTokenDecoderTest {
    @Test
    fun `등록한 계측 토큰을 받는다`() {
        val token = TestMetricsTargetsTokens.token()

        assertEquals(InstrumentationPurpose.METRICS_TARGETS.subject, decoder(token).decode(token).subject)
    }

    @Test
    fun `등록한 토큰과 다르면 만료 전이어도 거절한다`() {
        val rotatedOut = TestMetricsTargetsTokens.token()

        assertFailsWith<BadJwtException> { decoder(TestMetricsTargetsTokens.token()).decode(rotatedOut) }
    }

    @Test
    fun `aud·scope·sub·token_use·발급자가 용도와 다르면 거절한다`() {
        val tokens =
            mapOf(
                "aud" to TestMetricsTargetsTokens.token { audience(listOf("gscode-app-access")) },
                "aud 여러 개" to TestMetricsTargetsTokens.token { audience(listOf("gscode-ops-metrics", "gscode-app-access")) },
                "scope" to TestMetricsTargetsTokens.token { claim("scope", "app:metrics:read") },
                "scope 목록" to TestMetricsTargetsTokens.token { claim("scope", listOf("metrics:targets:read")) },
                "scope 없음" to TestMetricsTargetsTokens.token { claims { it.remove("scope") } },
                "sub" to TestMetricsTargetsTokens.token { subject(InstrumentationPurpose.PROMETHEUS.subject) },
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
