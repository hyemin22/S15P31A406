package kr.co.gscode.auth.appaccess.service

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/** 수집 작업과 같은 큐에서 Redis·DB를 점검한다. 인증 요청 스레드에는 DB 대기를 추가하지 않는다. */
@Component
class AccessCollectionHealth(
    private val jdbc: JdbcTemplate,
    private val redis: StringRedisTemplate,
    @param:Qualifier("appAccessRecordExecutor") private val executor: Executor,
    private val properties: AppAccessProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val failedAt = AtomicReference<Instant?>()

    fun failed() {
        failedAt.compareAndSet(null, clock.instant())
    }

    @Scheduled(fixedDelayString = "60000", initialDelayString = "1000")
    fun probe() {
        if (!properties.enabled) return
        try {
            executor.execute { check() }
        } catch (_: RuntimeException) {
            failed()
        }
    }

    fun check() {
        try {
            // 접속 요청이 없어도 실제 수집 경로의 Redis·DB가 정상인지 확인한다.
            redis.opsForValue().set("auth:access-collection:probe", "1", java.time.Duration.ofMinutes(2))
            val failure = failedAt.get()
            if (failure != null) sample(failure, false)
            sample(clock.instant(), failure == null)
            if (failure != null) failedAt.compareAndSet(failure, null)
        } catch (e: RuntimeException) {
            failed()
            log.warn("접속 수집기 점검 실패. 다음 점검까지 자동 정리를 보류합니다. reason={}", e.javaClass.simpleName)
        }
    }

    private fun sample(
        at: Instant,
        healthy: Boolean,
    ) {
        jdbc.update(
            "INSERT INTO access_collection_sample(checked_at,healthy) VALUES (date_trunc('minute',?::timestamptz),?) " +
                "ON CONFLICT(checked_at) DO UPDATE SET healthy = access_collection_sample.healthy AND EXCLUDED.healthy",
            OffsetDateTime.ofInstant(at, ZoneOffset.UTC),
            healthy,
        )
    }
}
