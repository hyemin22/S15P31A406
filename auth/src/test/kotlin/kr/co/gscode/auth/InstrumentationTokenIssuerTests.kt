package kr.co.gscode.auth

import kr.co.gscode.auth.instrumentation.InstrumentationTokenIssuer
import kr.co.gscode.auth.instrumentation.InstrumentationTokenProperties
import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class InstrumentationTokenIssuerTests {
    private val now = Instant.parse("2026-10-22T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun issuerSignsEachPurposeForNinetyDaysWithNoUserRolesAndUniqueTokenId() {
        val issuer = InstrumentationTestTokens.issuer(clock)
        for (purpose in InstrumentationPurpose.entries) {
            val token = issuer.issue(purpose)
            val decoded =
                InstrumentationJwt
                    .decoder(
                        InstrumentationTestTokens.key.toRSAPublicKey(),
                        InstrumentationTestTokens.jwtProperties.issuer,
                        purpose,
                        clock,
                    ).decode(token.tokenValue)
            assertEquals(now.plus(Duration.ofDays(90)), decoded.expiresAt)
            assertEquals(purpose.scope, decoded.getClaimAsString("scope"))
            assertNull(decoded.getClaim<Any>("roles"))
            assertNull(decoded.getClaim<Any>("sid"))
            assertNotEquals(token.id, issuer.issue(purpose).id)
        }
    }

    @Test
    fun lifetimeIsConfigurableButCannotBeUnlimited() {
        assertFailsWith<IllegalArgumentException> { InstrumentationTokenProperties(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { InstrumentationTokenProperties(Duration.ofDays(366)) }
        val issuer =
            InstrumentationTokenIssuer(
                InstrumentationTestTokens.encoder,
                InstrumentationTestTokens.jwtProperties,
                InstrumentationTokenProperties(Duration.ofDays(365)),
                clock,
            )
        assertEquals(now.plus(Duration.ofDays(365)), issuer.issue(InstrumentationPurpose.PROMETHEUS).expiresAt)
    }
}
