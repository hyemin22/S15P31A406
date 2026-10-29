package kr.co.gscode.app.clienterror.service

import ch.qos.logback.classic.Level
import kr.co.gscode.app.clienterror.LogCapture
import kr.co.gscode.app.clienterror.dto.ClientErrorRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientErrorServiceTest {
    private val clock = MutableClock(Instant.parse("2026-10-28T09:00:00Z"))
    private val service = ClientErrorService(clock)
    private val logs = LogCapture(ClientErrorService::class.java)

    @AfterEach
    fun tearDown() {
        logs.close()
    }

    @Test
    fun `MDC source=FE를 붙여 ERROR 한 건으로 기록하고 MDC를 되돌린다`() {
        service.record(ClientErrorRequest(message = "TypeError: 실패", stack = "at main.ts:1", page = "/orders"))

        val event = logs.events(Level.ERROR).single()
        assertEquals("FE", event.mdcPropertyMap["source"])
        assertEquals("프론트 오류: TypeError: 실패 (화면: /orders)\nat main.ts:1", event.formattedMessage)
        assertNull(MDC.get("source"))
    }

    @Test
    fun `받은 값의 길이를 다시 자르고 화면 주소에서 쿼리와 해시를 뺀다`() {
        service.record(
            ClientErrorRequest(
                message = "m".repeat(600),
                stack = "s".repeat(5000),
                page = "/orders?user=kim#details",
            ),
        )

        val (message, page, stack) = logs.events(Level.ERROR).single().argumentArray
        assertEquals(500, (message as String).length)
        assertEquals(4000, (stack as String).length)
        assertEquals("/orders", page)
    }

    @Test
    fun `메시지와 화면의 줄바꿈은 한 줄로 바꾼다`() {
        service.record(ClientErrorRequest(message = "첫 줄\r\n가짜 로그", page = "/a\n/b"))

        val (message, page) = logs.events(Level.ERROR).single().argumentArray
        assertEquals("첫 줄 가짜 로그", message)
        assertEquals("/a /b", page)
    }

    @Test
    fun `메시지가 없으면 기록하지 않는다`() {
        service.record(ClientErrorRequest(message = " ", page = "/"))
        service.record(ClientErrorRequest(stack = "at main.ts:1"))

        assertTrue(logs.events.isEmpty())
    }

    @Test
    fun `1분에 60건을 넘으면 버리고 WARN은 그 분에 한 번만 남긴다`() {
        repeat(70) { service.record(ClientErrorRequest(message = "실패 $it")) }

        assertEquals(60, logs.events(Level.ERROR).size)
        val warn = logs.events(Level.WARN).single()
        assertNull(warn.mdcPropertyMap["source"])
    }

    @Test
    fun `분이 바뀌면 다시 기록한다`() {
        repeat(61) { service.record(ClientErrorRequest(message = "실패 $it")) }

        clock.instant = clock.instant.plusSeconds(60)
        repeat(61) { service.record(ClientErrorRequest(message = "다음 분 $it")) }

        assertEquals(120, logs.events(Level.ERROR).size)
        assertEquals(2, logs.events(Level.WARN).size)
    }

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
