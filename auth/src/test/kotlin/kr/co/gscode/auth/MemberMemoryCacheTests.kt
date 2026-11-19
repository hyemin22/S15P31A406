package kr.co.gscode.auth

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.service.MemberMemoryCache
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.session.repository.Member
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.service.PlatformTokenService
import kr.co.gscode.auth.token.service.RefreshTokenService
import kr.co.gscode.common.auth.PlatformRole
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 회원 메모리 캐시(ADR 0059, S15P31A406-598): TTL·즉시 무효화·크기 상한과, 권한 회수가 TTL 안에서만 늦는지 확인합니다. */
class MemberMemoryCacheTests {
    private var now = 0L
    private val second = Duration.ofSeconds(1).toNanos()
    private val developer = Member(7, PlatformRole.DEVELOPER, true, "영업팀")
    private val loads = mutableListOf<Long>()
    private var current: Member? = developer

    private fun cache(
        ttl: Duration = Duration.ofSeconds(1),
        max: Int = 10_000,
    ) = MemberMemoryCache(AccessCacheProperties(memberTimeToLive = ttl, memberMaxEntries = max)) { now }

    private fun load(id: Long): Member? {
        loads += id
        return current?.copy(id = id)
    }

    @Test
    fun sameMemberIsReadFromDatabaseOnceWithinTimeToLiveAndAgainAfterIt() {
        val cache = cache()
        repeat(3) { assertEquals(developer, cache.get(7, ::load)) }
        assertEquals(listOf(7L), loads)
        now += second - 1
        cache.get(7, ::load)
        assertEquals(1, loads.size)
        now += 1
        cache.get(7, ::load)
        assertEquals(2, loads.size)
    }

    @Test
    fun zeroTimeToLiveTurnsTheCacheOffAndReadsEveryTime() {
        val cache = cache(Duration.ZERO)
        repeat(3) { cache.get(7, ::load) }
        assertEquals(3, loads.size)
        assertEquals(0, cache.size)
    }

    /** 알림 없이 DB에서 권한을 회수하면 길어야 TTL 동안만 이전 값이 쓰이고, TTL이 지나면 바로 막힙니다. */
    @Test
    fun revokedRoleIsStillSeenOnlyUntilTimeToLiveEnds() {
        val cache = cache()
        assertEquals(PlatformRole.DEVELOPER, cache.get(7, ::load)?.role)
        current = developer.copy(active = false)
        now += second / 2
        assertEquals(true, cache.get(7, ::load)?.active)
        now += second / 2
        assertEquals(false, cache.get(7, ::load)?.active)
    }

    /** members 알림(또는 역할 변경)을 받으면 TTL을 기다리지 않고 다음 판정이 새 값을 읽습니다. */
    @Test
    fun invalidationMakesTheNextReadUseTheNewValueImmediately() {
        val cache = cache()
        cache.get(7, ::load)
        cache.get(8, ::load)
        current = developer.copy(role = PlatformRole.REVIEWER)
        cache.invalidateAll()
        assertEquals(0, cache.size)
        assertEquals(PlatformRole.REVIEWER, cache.get(7, ::load)?.role)
        assertEquals(PlatformRole.REVIEWER, cache.get(8, ::load)?.role)
        // 회원 한 명만 지우면 다른 회원의 값은 남습니다.
        current = developer.copy(active = false)
        cache.invalidate(7)
        assertEquals(false, cache.get(7, ::load)?.active)
        assertEquals(true, cache.get(8, ::load)?.active)
        assertEquals(listOf(7L, 8L, 7L, 8L, 7L), loads)
    }

    /** 무효화와 겹쳐 진행 중이던 DB 조회 결과(이전 값)는 넣지 않습니다. */
    @Test
    fun loadThatOverlapsInvalidationIsNotStored() {
        val cache = cache()
        val result =
            cache.get(7) {
                cache.invalidateAll()
                developer
            }
        assertEquals(developer, result)
        assertEquals(0, cache.size)
        cache.get(7, ::load)
        assertEquals(listOf(7L), loads)
    }

    @Test
    fun entriesStayWithinTheConfiguredLimitAndExpiredOnesAreClearedFirst() {
        val cache = cache(max = 2)
        cache.get(1, ::load)
        cache.get(2, ::load)
        cache.get(3, ::load)
        assertEquals(2, cache.size)
        // 가득 차면 새 회원은 DB 값을 쓰되 넣지 않으므로 매번 읽습니다.
        cache.get(3, ::load)
        assertEquals(listOf(1L, 2L, 3L, 3L), loads)
        now += second
        cache.get(3, ::load)
        assertEquals(1, cache.size)
        cache.get(3, ::load)
        assertEquals(5, loads.size)
    }

    @Test
    fun timeToLiveAndLimitAreBounded() {
        assertFailsWith<IllegalArgumentException> { AccessCacheProperties(memberTimeToLive = Duration.ofMillis(2001)) }
        assertFailsWith<IllegalArgumentException> { AccessCacheProperties(memberTimeToLive = Duration.ofMillis(-1)) }
        assertFailsWith<IllegalArgumentException> { AccessCacheProperties(memberMaxEntries = 0) }
        AccessCacheProperties(memberTimeToLive = Duration.ofSeconds(2), memberMaxEntries = 100_000)
    }

    /** 판정 경로(SessionService.activeMember)에서도 권한 회수 직후의 접근은 TTL 안에서만 허용됩니다. */
    @Test
    fun activeMemberAllowsRevokedMemberOnlyWithinTimeToLive() {
        val instant = Instant.parse("2026-11-19T00:00:00Z")
        val repository = mock(AuthRepository::class.java)
        val sessions = mock(RedisSessionRepository::class.java)
        val memory = cache()
        val service =
            SessionService(
                repository,
                mock(kr.co.gscode.auth.accesscache.service.AccessCacheService::class.java),
                mock(BrowserSessionRepository::class.java),
                AppAccessProperties(),
                sessions,
                mock(PlatformTokenService::class.java),
                mock(RefreshTokenService::class.java),
                AuthProperties(listOf("https://front.example.invalid"), "https://front.example.invalid/callback"),
                Clock.fixed(instant, ZoneOffset.UTC),
                memory,
            )
        val session = LoginSession(UUID.randomUUID(), 7, instant.plusSeconds(300), 1, "epoch")
        given(repository.member(7)).willReturn(developer, developer.copy(active = false))

        assertEquals(developer, service.activeMember(session, 7, "epoch"))
        now += second - 1
        assertEquals(developer, service.activeMember(session, 7, "epoch"))
        now += 1
        assertNull(service.activeMember(session, 7, "epoch"))
        verify(repository, times(2)).member(7)
        // 세대가 바뀐 세션(역할 변경·회수)은 캐시와 상관없이 바로 막습니다.
        assertNull(service.activeMember(session, 7, "rotated"))
        assertNull(service.activeMember(null, 7, "epoch"))
    }
}
