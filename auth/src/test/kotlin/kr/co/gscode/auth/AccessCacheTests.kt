package kr.co.gscode.auth

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.repository.AccessCacheEntry
import kr.co.gscode.auth.accesscache.repository.AccessCacheKind
import kr.co.gscode.auth.accesscache.repository.RedisAccessCacheStore
import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppAccessRepository
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.repository.Member
import kr.co.gscode.common.auth.PlatformRole
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AccessCacheTests {
    private val store = mock(RedisAccessCacheStore::class.java)
    private val apps = mock(AppAccessRepository::class.java)
    private val members = mock(AuthRepository::class.java)
    private val transactions = CacheTestTransactions()
    private val clock = Clock.fixed(Instant.parse("2026-10-21T00:00:00Z"), ZoneOffset.UTC)
    private val json = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val properties = AccessCacheProperties()
    private val cache = AccessCacheService(store, apps, members, properties, transactions, json, clock)
    private val app = AppAccess(101, 7, "OPERATING", "dev", "pub")

    private fun appKind(): AccessCacheKind = org.mockito.ArgumentMatchers.eq(AccessCacheKind.APPS) ?: AccessCacheKind.APPS

    private fun ttl(): java.time.Duration = any(java.time.Duration::class.java) ?: java.time.Duration.ZERO

    @Test
    fun warmAppAndMemberHitsDoNotStartDbTransactionOrQueryRepositories() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true))
            .willReturn(AccessCacheEntry("generation", json.writeValueAsString(app)))
        val member = Member(7, PlatformRole.DEVELOPER, true)
        given(store.read(AccessCacheKind.MEMBERS, "7", clock.millis(), true))
            .willReturn(AccessCacheEntry("generation", json.writeValueAsString(member)))
        repeat(3) {
            assertEquals(app, cache.app("sales"))
            assertEquals(member, cache.member(7))
        }
        verifyNoInteractions(apps, members)
        assertEquals(0, transactions.begins)
    }

    @Test
    fun negativeCacheAvoidsRepeatedQueriesForUnknownDomain() {
        given(store.read(AccessCacheKind.APPS, "unknown", clock.millis(), true))
            .willReturn(AccessCacheEntry("generation", "__missing__"))
        assertEquals(null, cache.app("unknown"))
        verifyNoInteractions(apps)
        assertEquals(0, transactions.begins)
    }

    @Test
    fun missLoadsOnceThenSubsequentRequestUsesRedis() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true))
            .willReturn(AccessCacheEntry("g1", null), AccessCacheEntry("g1", null), AccessCacheEntry("g1", json.writeValueAsString(app)))
        given(store.lock(appKind(), anyString(), anyString())).willReturn(true)
        given(store.write(appKind(), anyString(), anyString(), anyString(), anyString(), ttl()))
            .willReturn(true)
        given(apps.find("sales")).willReturn(app)
        assertEquals(app, cache.app("sales"))
        assertEquals(app, cache.app("sales"))
        verify(apps, times(1)).find("sales")
        assertEquals(1, transactions.begins)
    }

    @Test
    fun invalidationDuringLoadDiscardsOldSnapshotAndReloadsBeforeReturning() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true))
            .willReturn(
                AccessCacheEntry("g1", null),
                AccessCacheEntry("g1", null),
                AccessCacheEntry("g2", null),
                AccessCacheEntry("g2", null),
            )
        given(store.lock(appKind(), anyString(), anyString())).willReturn(true)
        given(store.write(appKind(), anyString(), anyString(), anyString(), anyString(), ttl()))
            .willReturn(false, true)
        val stopped = app.copy(status = "STOPPED")
        given(apps.find("sales")).willReturn(app, stopped)
        assertEquals(stopped, cache.app("sales"))
        verify(apps, times(2)).find("sales")
    }

    @Test
    fun databaseFailureDoesNotCacheOrExtendTtlAndAlwaysReleasesOwnLock() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true)).willReturn(AccessCacheEntry("g1", null))
        given(store.lock(appKind(), anyString(), anyString())).willReturn(true)
        given(apps.find("sales")).willThrow(DataAccessResourceFailureException("unavailable"))
        assertFailsWith<DataAccessResourceFailureException> { cache.app("sales") }
        verify(store, never()).write(appKind(), anyString(), anyString(), anyString(), anyString(), ttl())
        verify(store).unlock(appKind(), anyString(), anyString())
    }

    @Test
    fun busyLoaderFailsClosedInsteadOfStartingAdditionalDatabaseLoads() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true)).willReturn(AccessCacheEntry("g1", null))
        assertFailsWith<DataAccessResourceFailureException> { cache.app("sales") }
        verifyNoInteractions(apps)
    }

    @Test
    fun roleInvalidationOccursOnlyAfterCommitAndNotAfterRollback() {
        TransactionTemplate(transactions).executeWithoutResult {
            cache.invalidateMembersAfterCommit()
            verifyNoInteractions(store)
            it.setRollbackOnly()
        }
        verifyNoInteractions(store)
        TransactionTemplate(transactions).executeWithoutResult {
            cache.invalidateMembersAfterCommit()
            verifyNoInteractions(store)
        }
        verify(store).invalidate(AccessCacheKind.MEMBERS)
    }

    @Test
    fun redisFailureDoesNotBypassCacheConsistencyWithDatabaseFallback() {
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), true))
            .willThrow(DataAccessResourceFailureException("redis unavailable"))
        assertFailsWith<DataAccessResourceFailureException> { cache.app("sales") }
        verifyNoInteractions(apps, members)
    }

    @Test
    fun scheduledRefreshDoesNotTurnIdleEntriesIntoRecentlyUsedEntries() {
        given(store.beginRefreshCycle(properties.refreshInterval)).willReturn(true)
        given(store.hotKeys(AccessCacheKind.APPS, clock.millis())).willReturn(setOf("sales"))
        given(store.hotKeys(AccessCacheKind.MEMBERS, clock.millis())).willReturn(emptySet())
        given(store.read(AccessCacheKind.APPS, "sales", clock.millis(), false))
            .willReturn(AccessCacheEntry("g1", json.writeValueAsString(app)))
        given(store.lock(appKind(), anyString(), anyString())).willReturn(true)
        given(store.write(appKind(), anyString(), anyString(), anyString(), anyString(), ttl())).willReturn(true)
        given(apps.find("sales")).willReturn(app.copy(status = "STOPPED"))
        cache.refreshHotEntries()
        verify(apps).find("sales")
        verify(store, never()).read(AccessCacheKind.APPS, "sales", clock.millis(), true)
    }

    @Test
    fun failedScheduledRefreshKeepsOriginalExpiration() {
        given(store.beginRefreshCycle(properties.refreshInterval)).willReturn(true)
        given(store.hotKeys(AccessCacheKind.APPS, clock.millis())).willReturn(setOf("sales"))
        given(store.hotKeys(AccessCacheKind.MEMBERS, clock.millis())).willReturn(emptySet())
        given(
            store.read(AccessCacheKind.APPS, "sales", clock.millis(), false),
        ).willReturn(AccessCacheEntry("g1", json.writeValueAsString(app)))
        given(store.lock(appKind(), anyString(), anyString())).willReturn(true)
        given(apps.find("sales")).willThrow(DataAccessResourceFailureException("unavailable"))
        cache.refreshHotEntries()
        verify(apps).find("sales")
        verify(store, never()).write(appKind(), anyString(), anyString(), anyString(), anyString(), ttl())
    }
}

private class CacheTestTransactions : AbstractPlatformTransactionManager() {
    var begins = 0

    override fun doGetTransaction(): Any = Any()

    override fun doBegin(
        transaction: Any,
        definition: TransactionDefinition,
    ) {
        begins++
    }

    override fun doCommit(status: DefaultTransactionStatus) { }

    override fun doRollback(status: DefaultTransactionStatus) { }
}
