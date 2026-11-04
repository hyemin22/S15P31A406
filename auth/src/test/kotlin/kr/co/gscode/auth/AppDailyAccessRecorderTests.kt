package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppDailyAccessConfiguration
import kr.co.gscode.auth.appaccess.repository.AppDailyAccessRepository
import kr.co.gscode.auth.appaccess.repository.RedisDailyAccessGate
import kr.co.gscode.auth.appaccess.service.AppAccessEnvironment
import kr.co.gscode.auth.appaccess.service.AppAccessRecord
import kr.co.gscode.auth.appaccess.service.AppDailyAccessRecorder
import kr.co.gscode.auth.appaccess.service.AuthorizedAppAccess
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.dao.DataAccessResourceFailureException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppDailyAccessRecorderTests {
    private val records = mock(AppDailyAccessRepository::class.java)
    private val gate = mock(RedisDailyAccessGate::class.java)
    private val clock = RecordingClock(Instant.parse("2026-10-23T14:59:59Z"))
    private val access = AuthorizedAppAccess(101, AppAccessEnvironment.DEV, 42)
    private val event = AppAccessRecord(access, clock.instant())
    private val direct = Executor { it.run() }
    private val recorder = AppDailyAccessRecorder(records, gate, direct, clock)

    private fun eventArg(value: AppAccessRecord = event): AppAccessRecord = eq(value) ?: value

    @Test
    fun `수집 큐가 포화되면 접속 결과는 유지하고 수집 실패를 기록한다`() {
        val health = mock(kr.co.gscode.auth.appaccess.service.AccessCollectionHealth::class.java)
        AppDailyAccessRecorder(records, gate, Executor { throw RejectedExecutionException() }, clock, health).record(access)
        verify(health).failed()
        verifyNoInteractions(records)
    }

    @Test
    fun capturesRequestTimeAndKstDateBeforeSubmittingWork() {
        var pending: Runnable? = null
        val deferred = AppDailyAccessRecorder(records, gate, Executor { pending = it }, clock)
        given(gate.acquire(eventArg(), anyString())).willReturn(true)
        deferred.record(access)
        verifyNoInteractions(records, gate)
        clock.now = clock.now.plusSeconds(2)
        assertNotNull(pending).run()
        verify(records).upsert(event)
        assertEquals(LocalDate.parse("2026-10-23"), event.accessDate)

        val next = AppAccessRecord(access, clock.instant())
        given(gate.acquire(eventArg(next), anyString())).willReturn(true)
        recorder.record(access)
        verify(records).upsert(next)
        assertEquals(LocalDate.parse("2026-10-24"), next.accessDate)
    }

    @Test
    fun suppressedRequestDoesNotWriteOrReleaseAnotherServersGate() {
        given(gate.acquire(eventArg(), anyString())).willReturn(false)
        recorder.record(access)
        verifyNoInteractions(records)
        verify(gate, never()).release(eventArg(), anyString())
    }

    @Test
    fun failedDatabaseWriteReleasesOwnGateAndTheNextRequestRetries() {
        given(gate.acquire(eventArg(), anyString())).willReturn(true)
        doThrow(DataAccessResourceFailureException("unavailable")).doNothing().`when`(records).upsert(event)
        recorder.record(access)
        val order = org.mockito.Mockito.inOrder(gate, records)
        order.verify(gate).acquire(eventArg(), anyString())
        order.verify(records).upsert(event)
        order.verify(gate).release(eventArg(), anyString())
        recorder.record(access)
        verify(records, org.mockito.Mockito.times(2)).upsert(event)
    }

    @Test
    fun redisFailureSkipsWritingAndDoesNotEscapeIntoAuthentication() {
        given(gate.acquire(eventArg(), anyString())).willThrow(DataAccessResourceFailureException("unavailable"))
        recorder.record(access)
        verifyNoInteractions(records)
        verify(gate, never()).release(eventArg(), anyString())
    }

    @Test
    fun releaseFailureAlsoLeavesAuthenticationUntouched() {
        given(gate.acquire(eventArg(), anyString())).willReturn(true)
        doThrow(DataAccessResourceFailureException("unavailable")).`when`(records).upsert(event)
        doThrow(DataAccessResourceFailureException("unavailable")).`when`(gate).release(eventArg(), anyString())
        recorder.record(access)
        verify(gate).release(eventArg(), anyString())
    }

    @Test
    fun rejectedSubmissionNeverRunsStorageWorkOnTheCallingThread() {
        AppDailyAccessRecorder(records, gate, Executor { throw RejectedExecutionException() }, clock).record(access)
        verifyNoInteractions(gate, records)
    }

    @Test
    fun executorIsBoundedAndSaturationNeverRunsStorageOnTheAuthenticationThread() {
        val executor = AppDailyAccessConfiguration().appAccessRecordExecutor()
        executor.initialize()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            executor.execute {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            repeat(256) { executor.execute {} }
            assertEquals(256, executor.threadPoolExecutor.queue.size)
            assertEquals(1, executor.poolSize)
            AppDailyAccessRecorder(records, gate, executor, clock).record(access)
            verifyNoInteractions(gate, records)
        } finally {
            release.countDown()
            executor.shutdown()
        }
    }
}

private class RecordingClock(
    var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)

    override fun instant(): Instant = now
}
