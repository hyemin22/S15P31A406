package kr.co.gscode.management.health

import kr.co.gscode.management.health.service.CommonOutageDetector
import kr.co.gscode.management.health.service.CommonOutageDetector.Round
import kr.co.gscode.management.health.service.CommonOutageProperties
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 공통 경로 장애 판단(기능 명세서 9.1.5, S15P31A406-602) 단위 테스트입니다. 기본 설정은 3개 이상 · 절반 이상 · 5분 묶기입니다. */
class CommonOutageDetectorTest {
    private val start = OffsetDateTime.parse("2026-11-19T10:00:00+09:00")
    private val detector = CommonOutageDetector(CommonOutageProperties())

    private fun at(round: Int) = start.plusSeconds(30L * round)

    @Test
    fun `실패가 3개 미만이면 모두 실패해도 앱별로 알린다`() {
        assertEquals(Round.Normal, detector.observe(checked = 2, failed = 2, at(0)))
    }

    @Test
    fun `실패가 절반 미만이면 3개 이상이어도 앱별로 알린다`() {
        assertEquals(Round.Normal, detector.observe(checked = 10, failed = 4, at(0)))
    }

    @Test
    fun `3개 이상이면서 절반 이상이 함께 실패하면 묶는다`() {
        assertEquals(Round.Grouping(at(0)), detector.observe(checked = 6, failed = 3, at(0)))
        assertEquals(Round.Grouping(at(0)), detector.observe(checked = 6, failed = 6, at(1)))
    }

    @Test
    fun `마지막으로 함께 실패한 뒤 5분 동안은 성공해도 묶고 그 뒤에 끝낸다`() {
        detector.observe(checked = 5, failed = 5, at(0))
        detector.observe(checked = 5, failed = 5, at(1))

        // 5분은 10회차입니다. 마지막 실패(1회차)에서 5분이 되기 전(10회차)까지는 묶습니다.
        (2..10).forEach { assertEquals(Round.Grouping(at(0)), detector.observe(checked = 5, failed = 0, at(it))) }
        assertEquals(Round.Ended(at(0), at(1), alerted = false), detector.observe(checked = 5, failed = 0, at(11)))
        assertEquals(Round.Normal, detector.observe(checked = 5, failed = 0, at(12)))
    }

    @Test
    fun `auth가 재시작을 반복해 실패와 성공이 번갈아도 한 장애로 묶는다`() {
        repeat(30) { round ->
            val failed = if (round % 4 < 2) 5 else 0
            assertEquals(Round.Grouping(at(0)), detector.observe(checked = 5, failed = failed, at(round)))
        }
    }

    @Test
    fun `공통 경로 장애 알림은 같은 장애에 한 번만 보내고 끝날 때 보냈는지 알려 준다`() {
        assertFalse(detector.markAlerted())
        detector.observe(checked = 3, failed = 3, at(0))

        assertTrue(detector.markAlerted())
        assertFalse(detector.markAlerted())
        assertEquals(Round.Ended(at(0), at(0), alerted = true), detector.observe(checked = 3, failed = 0, at(10)))

        detector.observe(checked = 3, failed = 3, at(20))
        assertTrue(detector.markAlerted())
    }

    @Test
    fun `끄면 묶지 않는다`() {
        val disabled = CommonOutageDetector(CommonOutageProperties(enabled = false))

        assertEquals(Round.Normal, disabled.observe(checked = 5, failed = 5, at(0)))
    }

    @Test
    fun `설정한 기준과 묶는 시간을 따른다`() {
        val custom =
            CommonOutageDetector(CommonOutageProperties(minFailedTargets = 2, minFailedRatio = 1.0, holdWindow = Duration.ofSeconds(30)))

        assertEquals(Round.Normal, custom.observe(checked = 3, failed = 2, at(0)))
        assertEquals(Round.Grouping(at(1)), custom.observe(checked = 2, failed = 2, at(1)))
        assertEquals(Round.Ended(at(1), at(1), alerted = false), custom.observe(checked = 2, failed = 0, at(2)))
    }

    @Test
    fun `지우면 진행 중이던 장애를 잊는다`() {
        detector.observe(checked = 3, failed = 3, at(0))
        detector.reset()

        assertEquals(Round.Normal, detector.observe(checked = 3, failed = 0, at(1)))
    }
}
