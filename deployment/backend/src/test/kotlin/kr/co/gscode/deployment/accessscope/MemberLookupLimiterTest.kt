package kr.co.gscode.deployment.accessscope

import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemberLookupLimiterTest {
    private var now = Instant.ofEpochMilli(60_000)
    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")

            override fun withZone(zone: ZoneId?): Clock = this

            override fun instant(): Instant = now
        }

    @Test
    fun `회원마다 1분에 10번까지 받고 다음 1분에 다시 받는다`() {
        val limiter = MemberLookupLimiter(clock)

        val allowed = (1..MemberLookupLimiter.LOOKUPS_PER_MINUTE + 1).map { limiter.tryAcquire(1L) }

        assertEquals(List(MemberLookupLimiter.LOOKUPS_PER_MINUTE) { true } + false, allowed)
        assertTrue(limiter.tryAcquire(2L))
        now = now.plusSeconds(59)
        assertFalse(limiter.tryAcquire(1L))
        now = now.plusSeconds(1)
        assertTrue(limiter.tryAcquire(1L))
    }
}
