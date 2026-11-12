package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LauncherDownloadTicketsTest {
    @Test
    fun identityIsBoundToLiveRequestAndVerifierAndSeparateFromInstaller() {
        val download = tickets.issue(artifact)
        val requestId = UUID.randomUUID().toString()
        val verifier = "v".repeat(43)
        val challenge =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            )
        val identity = tickets.issueIdentity(42, requestId, challenge)
        assertEquals(42, tickets.verifyIdentity(identity.ticket, requestId, verifier))
        assertEquals(artifact.filename, download.filename)
        assertEquals(artifact.sha256, download.sha256)
        assertFalse(identity.toString().contains(identity.ticket))
        assertFailsWith<BusinessException> { tickets.verifyIdentity(identity.ticket, UUID.randomUUID().toString(), verifier) }
        assertFailsWith<BusinessException> { tickets.verifyIdentity(identity.ticket, requestId, "x".repeat(43)) }
        assertFailsWith<BusinessException> { tickets.verifyIdentity(download.ticket, requestId, verifier) }
        assertFailsWith<BusinessException> { tickets.verify(identity.ticket) }
        assertFailsWith<BusinessException> { tickets.issueIdentity(42, "invalid", challenge) }
        assertFailsWith<BusinessException> { tickets.issueIdentity(42, requestId, "invalid") }
        val other = tickets.issueIdentity(43, requestId, challenge)
        assertEquals(43, tickets.verifyIdentity(other.ticket, requestId, verifier))
        clock.now = clock.now.plusSeconds(LauncherDownloadTickets.IDENTITY_SECONDS)
        assertFailsWith<BusinessException> { tickets.verifyIdentity(identity.ticket, requestId, verifier) }
        val refreshed = tickets.issueIdentity(42, requestId, challenge)
        assertEquals(42, tickets.verifyIdentity(refreshed.ticket, requestId, verifier))
    }

    private val clock = TicketClock()
    private val key = "fixture-download-signing-key-32-bytes-minimum"
    private val artifact = InstallerDownload(ByteArray(128), "1.0.0", "a".repeat(64), "b".repeat(64), false, 0.0, 0.0)
    private val tickets = LauncherDownloadTickets(key, clock)

    @Test
    fun scopedTicketWorksAcrossPodsAndRetryUntilExactExpiry() {
        val first = tickets.issue(artifact)
        val second = tickets.issue(artifact)
        val token = first.ticket
        assertFalse(first.ticket == second.ticket)
        assertFalse(first.downloadUrl.contains(key))
        assertFalse(first.toString().contains(first.ticket))
        val otherPod = LauncherDownloadTickets(key, clock)
        repeat(2) { assertTrue(otherPod.verify(token).matches(artifact)) }
        assertFalse(otherPod.verify(token).matches(artifact.copy(sha256 = "c".repeat(64))))
        assertFalse(otherPod.verify(token).matches(artifact.copy(version = "1.0.1")))
        assertFalse(otherPod.verify(token).matches(artifact.copy(sourceSha256 = "d".repeat(64))))
        clock.now = first.expiresAt
        assertEquals(ErrorCode.PLUGIN_DOWNLOAD_TICKET_INVALID, assertFailsWith<BusinessException> { otherPod.verify(token) }.errorCode)
    }

    @Test
    fun forgedForeignMalformedAndFutureTicketsAreRejected() {
        val token = tickets.issue(artifact).ticket
        val payload = token.substringBefore('.')
        for (bad in listOf("", "Bearer fixture", "../file.exe", "$payload.${"a".repeat(43)}", "a".repeat(2049), token + ".extra")) {
            assertEquals(ErrorCode.PLUGIN_DOWNLOAD_TICKET_INVALID, assertFailsWith<BusinessException> { tickets.verify(bad) }.errorCode)
        }
        val otherKey = LauncherDownloadTickets("another-fixture-signing-key-32-bytes-minimum", clock)
        assertFailsWith<BusinessException> { otherKey.verify(token) }
        clock.now = clock.now.minusSeconds(10)
        assertFailsWith<BusinessException> { tickets.verify(token) }
    }

    @Test
    fun missingSigningKeyNeverCreatesPublicOrPodLocalFallback() {
        val missing = LauncherDownloadTickets("", clock)
        assertEquals(ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE, assertFailsWith<BusinessException> { missing.issue(artifact) }.errorCode)
        assertEquals(ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE, assertFailsWith<BusinessException> { missing.verify("invalid") }.errorCode)
    }

    @Test
    fun blankOptionalKeyUsesExistingSharedKeyAndExplicitKeyTakesPrecedence() {
        val fromShared = LauncherDownloadTickets("", clock, key).issue(artifact)
        assertTrue(tickets.verify(fromShared.ticket).matches(artifact))
        val explicit = LauncherDownloadTickets(key, clock, "different-existing-shared-key-32-bytes-long").issue(artifact)
        assertTrue(tickets.verify(explicit.ticket).matches(artifact))
    }
}

class TicketClock(
    var now: Instant = Instant.parse("2026-11-04T00:00:00Z"),
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
}
