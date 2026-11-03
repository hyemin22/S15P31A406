package kr.co.gscode.deployment.datalake

import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals

class AthenaUsageMeterTest {
    private val mb = AthenaUsageMeter.MB

    @Test
    fun `과금량은 요금이 붙는 조회마다 MB로 올림하고 최소 10MB다`() {
        assertEquals(10 * mb, AthenaUsageMeter.billable(run("a", scanned = 1_216_931)))
        assertEquals(12 * mb, AthenaUsageMeter.billable(run("b", scanned = 11 * mb + 1)))
        assertEquals(0, AthenaUsageMeter.billable(run("c", scanned = 0, billed = false)), "DDL·실패한 조회는 요금이 없습니다.")
    }

    @Test
    fun `하루 한도를 넘으면 그 앱 작업 그룹만 끄고, 한국 시간 다음 날 다시 켠다`() {
        val clock = MutableClock(Instant.parse("2026-11-03T05:00:00Z"))
        val workgroups = FakeWorkgroups()
        workgroups.add(12, (1..3).map { run("q$it", submittedAt = clock.now.minusSeconds(it.toLong())) })
        workgroups.add(13, listOf(run("other", submittedAt = clock.now)))
        val meter = AthenaUsageMeter(workgroups, dailyQuotaBytes = 30 * mb, clock = clock)

        meter.check()
        assertEquals(30 * mb, meter.billedBytes(12))
        assertEquals(false, workgroups.enabled[12], "10MB 세 번이면 한도 30MB에 닿습니다.")
        assertEquals(true, workgroups.enabled[13])

        // 다시 세도 이미 센 조회는 더하지 않습니다.
        meter.check()
        assertEquals(30 * mb, meter.billedBytes(12))

        // 한국 시간 0시(UTC 15시)가 지나면 어제 조회는 세지 않아 다시 켭니다.
        clock.now = Instant.parse("2026-11-03T15:00:01Z")
        meter.check()
        assertEquals(0, meter.billedBytes(12))
        assertEquals(true, workgroups.enabled[12])
    }

    @Test
    fun `실행 중인 조회는 끝난 뒤에 세고, 여러 쪽의 기록을 어제 조회가 나올 때까지 읽는다`() {
        val clock = MutableClock(Instant.parse("2026-11-03T05:00:00Z"))
        val workgroups = FakeWorkgroups(pageSize = 2)
        val running = run("running", submittedAt = clock.now, finished = false)
        workgroups.add(
            12,
            listOf(running) +
                (1..4).map { run("done$it", submittedAt = clock.now.minusSeconds(it.toLong())) } +
                run("yesterday", submittedAt = Instant.parse("2026-11-02T14:00:00Z")),
        )
        val meter = AthenaUsageMeter(workgroups, dailyQuotaBytes = 1024 * mb, clock = clock)

        meter.check()
        assertEquals(40 * mb, meter.billedBytes(12), "어제(한국 시간) 조회와 실행 중인 조회는 빼고 넷입니다.")

        workgroups.finish(12, "running")
        meter.check()
        assertEquals(50 * mb, meter.billedBytes(12))
    }

    private fun run(
        id: String,
        submittedAt: Instant = Instant.parse("2026-11-03T05:00:00Z"),
        scanned: Long = 1_216_931,
        billed: Boolean = true,
        finished: Boolean = true,
    ) = AthenaQueryRun(id, submittedAt, finished, billed, scanned)

    private class MutableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: ZoneId?) = this

        override fun instant(): Instant = now
    }

    private class FakeWorkgroups(
        private val pageSize: Int = 50,
    ) : AthenaWorkgroups {
        val enabled = HashMap<Long, Boolean>()
        private val runs = HashMap<Long, MutableList<AthenaQueryRun>>()

        fun add(
            appId: Long,
            list: List<AthenaQueryRun>,
        ) {
            enabled[appId] = true
            runs[appId] = list.sortedByDescending { it.submittedAt }.toMutableList()
        }

        fun finish(
            appId: Long,
            id: String,
        ) {
            val list = checkNotNull(runs[appId])
            val index = list.indexOfFirst { it.id == id }
            list[index] = list[index].copy(finished = true)
        }

        override fun ensure(appId: Long) {
            enabled.putIfAbsent(appId, true)
        }

        override fun delete(appId: Long) {
            enabled.remove(appId)
        }

        override fun appIds(): List<Long> = enabled.keys.sorted()

        override fun isEnabled(appId: Long): Boolean? = enabled[appId]

        override fun setEnabled(
            appId: Long,
            enabled: Boolean,
        ) {
            this.enabled[appId] = enabled
        }

        override fun runs(
            appId: Long,
            nextToken: String?,
        ): AthenaQueryPage {
            val all = runs[appId].orEmpty()
            val from = nextToken?.toInt() ?: 0
            val to = minOf(from + pageSize, all.size)
            return AthenaQueryPage(all.subList(from, to), to.takeIf { it < all.size }?.toString())
        }
    }
}
