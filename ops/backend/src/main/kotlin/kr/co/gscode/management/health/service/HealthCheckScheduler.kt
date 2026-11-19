package kr.co.gscode.management.health.service

import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.health.repository.HealthCheckTargetRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 30초마다 헬스체크를 실행합니다(기능 명세서 9.1.4). 리더 인스턴스에서만 돌고,
 * 대상을 가상 스레드로 한꺼번에 검사한 뒤 결과를 대상마다 따로 남깁니다. 한 대상의 저장이 실패해도 나머지는 남깁니다.
 * 여러 앱이 함께 실패하면 공통 경로 장애로 보고 앱별 장애 알림 대신 공통 경로 장애 알림 하나를 보냅니다(9.1.5, S15P31A406-602).
 */
@Component
class HealthCheckScheduler(
    private val leaderElection: LeaderElection,
    private val targetRepository: HealthCheckTargetRepository,
    private val probe: ActuatorHealthProbe,
    private val appHealthService: AppHealthService,
    private val properties: HealthCheckProperties,
    commonOutageProperties: CommonOutageProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val commonOutage = CommonOutageDetector(commonOutageProperties)

    /** 모든 대상을 한 번 검사한다. 리더가 아니면 아무것도 하지 않는다. */
    @Scheduled(fixedRate = 30, timeUnit = TimeUnit.SECONDS)
    fun checkAll() {
        if (!leaderElection.isLeader()) {
            commonOutage.reset()
            return
        }
        val targets = targetRepository.findTargets()
        val at = OffsetDateTime.now(clock)
        val urls = targets.map(properties::urlOf)
        val results =
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                urls.map { url -> executor.submit(Callable { probe.isUp(url) }) }.map { it.get() }
            }
        // 재시작 작업 중인 환경은 실패가 당연하므로 공통 경로 장애 판단에서 뺍니다.
        val counted = targets.indices.filterNot { targets[it].operationInProgress }
        val failed = counted.count { !results[it] }
        val round = commonOutage.observe(counted.size, failed, at)
        // 끝난 공통 경로 장애의 복구를 먼저 알리고, 그 뒤에도 열리지 않는 앱은 이번 검사에서 앱별로 알립니다.
        if (round is CommonOutageDetector.Round.Ended && round.alerted) {
            notifyCommonOutage(at) { appHealthService.alertCommonOutageRecovered(round.since, round.lastSeenAt) }
        }
        val grouping = round is CommonOutageDetector.Round.Grouping
        var held = 0
        targets.forEachIndexed { index, target ->
            try {
                if (appHealthService.record(target, urls[index], results[index], at, holdAlerts = grouping)) held++
            } catch (e: Exception) {
                log.error("헬스체크 결과를 남기지 못했습니다. appId={}, env={}", target.appId, target.env, e)
            }
        }
        // 앱별 장애 알림을 하나라도 묶었으면 공통 경로 장애를 한 번 알립니다. 장애 판정(3회 연속 실패) 전에 회복하면 알리지 않습니다.
        if (round is CommonOutageDetector.Round.Grouping && held > 0 && commonOutage.markAlerted()) {
            log.warn("공통 경로 장애로 앱별 장애 알림을 묶습니다. failed={}, checked={}, since={}", failed, counted.size, round.since)
            notifyCommonOutage(at) { appHealthService.alertCommonOutage(round.since, failed, counted.size) }
        }
    }

    private fun notifyCommonOutage(
        at: OffsetDateTime,
        send: () -> Unit,
    ) {
        try {
            send()
        } catch (e: Exception) {
            log.error("공통 경로 장애 알림을 보내지 못했습니다. at={}", at, e)
        }
    }
}
