package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LauncherDownloadTicketsTest {
    @Test
    fun installerIdentityIsCallerBoundArtifactBoundAndShortLivedWithoutChangingSharedBytes() {
        val download = tickets.issue(artifact, 42)
        val grant = tickets.verify(download.ticket)
        val identity = checkNotNull(grant.identityTicket)
        assertEquals(42, tickets.verifyIdentity(identity, artifact.sha256))
        assertTrue(download.filename.startsWith("GSCode-Setup-1.0.0--"))
        assertTrue(download.filename.length < 200)
        assertEquals(artifact.sha256, download.sha256)
        assertFalse(download.toString().contains(identity))
        assertFalse(grant.toString().contains(identity))
        assertFailsWith<BusinessException> { tickets.verifyIdentity(identity, "c".repeat(64)) }
        assertFailsWith<BusinessException> { tickets.verifyIdentity(download.ticket, artifact.sha256) }
        assertFailsWith<BusinessException> { tickets.verify(identity) }
        val other = checkNotNull(tickets.verify(tickets.issue(artifact, 43).ticket).identityTicket)
        assertEquals(43, tickets.verifyIdentity(other, artifact.sha256))
        clock.now = clock.now.plusSeconds(LauncherDownloadTickets.IDENTITY_SECONDS)
        assertFailsWith<BusinessException> { tickets.verifyIdentity(identity, artifact.sha256) }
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
