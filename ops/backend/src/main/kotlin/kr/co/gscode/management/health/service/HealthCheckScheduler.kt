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
 */
@Component
class HealthCheckScheduler(
    private val leaderElection: LeaderElection,
    private val targetRepository: HealthCheckTargetRepository,
    private val probe: ActuatorHealthProbe,
    private val appHealthService: AppHealthService,
    private val properties: HealthCheckProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 모든 대상을 한 번 검사한다. 리더가 아니면 아무것도 하지 않는다. */
    @Scheduled(fixedRate = 30, timeUnit = TimeUnit.SECONDS)
    fun checkAll() {
        if (!leaderElection.isLeader()) return
        val targets = targetRepository.findTargets()
        val at = OffsetDateTime.now(clock)
        val urls = targets.map(properties::urlOf)
        val results =
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                urls.map { url -> executor.submit(Callable { probe.isUp(url) }) }.map { it.get() }
            }
        targets.forEachIndexed { index, target ->
            try {
                appHealthService.record(target, urls[index], results[index], at)
            } catch (e: Exception) {
                log.error("헬스체크 결과를 남기지 못했습니다. appId={}, env={}", target.appId, target.env, e)
            }
        }
    }
}
