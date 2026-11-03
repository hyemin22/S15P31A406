package kr.co.gscode.deployment.datalake

import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 앱마다 오늘(한국 시간) Athena 과금량을 세고, 하루 한도를 넘은 앱의 작업 그룹을 끕니다(ADR 0043 4절).
 * 다음 날 과금량이 한도 아래로 돌아오면 다시 켭니다. 작업 그룹을 켜고 끄는 것은 이 클래스뿐이라 따로 상태를 저장하지 않습니다.
 *
 * - 과금량은 Athena 요금과 같게 셉니다. 요금이 붙는 조회마다 읽은 양을 MB로 올림하고, 10MB보다 적으면 10MB입니다.
 * - 끝난 조회만 셉니다. 이미 센 조회는 기억해 두고, 최근 기록부터 읽다가 이미 센 조회만 남거나 오늘 전 조회가 나오면 멈춥니다.
 *   배포 플랫폼이 다시 뜨면 오늘 기록을 처음부터 다시 셉니다(하루 한도 안이라 많아야 수백 건).
 */
class AthenaUsageMeter(
    private val workgroups: AthenaWorkgroups,
    private val dailyQuotaBytes: Long,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = ZoneId.of("Asia/Seoul"),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private class Usage(
        val day: LocalDate,
    ) {
        val counted = HashSet<String>()
        var billedBytes = 0L
    }

    private val usage = HashMap<Long, Usage>()

    /** 오늘 [appId]가 쓴 과금량(바이트)입니다. 아직 세지 않았으면 0입니다. */
    @Synchronized
    fun billedBytes(appId: Long): Long = usage[appId]?.takeIf { it.day == today() }?.billedBytes ?: 0

    /** 작업 그룹이 있는 모든 앱을 셉니다. 한 앱이 실패해도 다른 앱은 계속합니다. */
    @Synchronized
    fun check() {
        val appIds = workgroups.appIds()
        usage.keys.retainAll(appIds.toSet())
        appIds.forEach { appId ->
            runCatching { check(appId) }.onFailure { log.warn("Athena 사용량을 세지 못했습니다. appId={}", appId, it) }
        }
    }

    private fun check(appId: Long) {
        val day = today()
        val current = usage[appId]?.takeIf { it.day == day } ?: Usage(day).also { usage[appId] = it }
        count(appId, current, day.atStartOfDay(zone).toInstant())

        val over = current.billedBytes >= dailyQuotaBytes
        when (workgroups.isEnabled(appId)) {
            true ->
                if (over) {
                    workgroups.setEnabled(appId, false)
                    log.warn(
                        "Athena 하루 한도를 넘어 앱 작업 그룹을 껐습니다. appId={} billedMb={} quotaMb={}",
                        appId,
                        current.billedBytes / MB,
                        dailyQuotaBytes / MB,
                    )
                }
            false ->
                if (!over) {
                    workgroups.setEnabled(appId, true)
                    log.info("새 날이 되어 앱 작업 그룹을 다시 켰습니다. appId={}", appId)
                }
            null -> Unit
        }
    }

    private fun count(
        appId: Long,
        usage: Usage,
        since: Instant,
    ) {
        var token: String? = null
        do {
            val page = workgroups.runs(appId, token)
            val fresh = page.runs.filter { it.id !in usage.counted }
            fresh.filter { it.finished && !it.submittedAt.isBefore(since) }.forEach {
                usage.counted += it.id
                usage.billedBytes += billable(it)
            }
            val reachedYesterday = page.runs.any { it.submittedAt.isBefore(since) }
            token = page.nextToken.takeUnless { reachedYesterday || fresh.isEmpty() }
        } while (token != null)
    }

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), zone)

    companion object {
        const val MB = 1024L * 1024L

        /** Athena 최소 과금입니다(조회마다 10MB). */
        const val MIN_BILLED_BYTES = 10 * MB

        /** 조회 하나의 과금량입니다. 요금이 없는 조회는 0, 있으면 MB로 올림하고 최소 10MB입니다. */
        fun billable(run: AthenaQueryRun): Long {
            if (!run.billed) return 0
            val rounded = (run.scannedBytes + MB - 1) / MB * MB
            return maxOf(rounded, MIN_BILLED_BYTES)
        }
    }
}
