package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.service.AccessCollectionHealth
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doNothing
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class AccessCollectionHealthTests {
    private val jdbc = mock(JdbcTemplate::class.java)
    private val redis = mock(StringRedisTemplate::class.java)
    private val at = Instant.parse("2026-11-04T00:00:00Z")
    private val clock = Clock.fixed(at, ZoneOffset.UTC)
    private val timestamp = OffsetDateTime.ofInstant(at, ZoneOffset.UTC)

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, String>
    private val ttl = java.time.Duration.ofMinutes(2)

    @BeforeEach
    fun setup() {
        given(redis.opsForValue()).willReturn(values)
    }

    @Test
    fun `트래픽 없이 같은 수집 큐에서 Redis와 DB 점검 성공을 기록한다`() {
        val health = AccessCollectionHealth(jdbc, redis, Executor { it.run() }, AppAccessProperties(enabled = true), clock)
        health.probe()
        verify(values).set("auth:access-collection:probe", "1", ttl)
        verify(jdbc).update(anyString(), eq(timestamp), eq(true))
    }

    @Test
    fun `Redis 쓰기 실패도 복구 후 실패 증거로 남긴다`() {
        doThrow(IllegalStateException("read only")).`when`(values).set("auth:access-collection:probe", "1", ttl)
        val health = AccessCollectionHealth(jdbc, redis, Executor { it.run() }, AppAccessProperties(enabled = true), clock)
        health.check()
        doNothing().`when`(values).set("auth:access-collection:probe", "1", ttl)
        health.check()
        verify(jdbc, times(2)).update(anyString(), eq(timestamp), eq(false))
    }

    @Test
    fun `큐가 거절한 기록은 다음 점검 성공으로 덮지 않고 실패 증거로 남긴다`() {
        val health =
            AccessCollectionHealth(jdbc, redis, Executor { throw RejectedExecutionException() }, AppAccessProperties(enabled = true), clock)
        health.probe()
        health.check()
        verify(jdbc, times(2)).update(anyString(), eq(timestamp), eq(false))
    }
}
