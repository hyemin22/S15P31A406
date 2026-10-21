package kr.co.gscode.auth

import kr.co.gscode.auth.accesscache.service.AccessCacheService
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
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SessionAccessCacheTests {
    private val repository = mock(AuthRepository::class.java)
    private val cache = mock(AccessCacheService::class.java)
    private val sessions = mock(RedisSessionRepository::class.java)
    private val now = Instant.parse("2026-10-21T00:00:00Z")
    private val session = LoginSession(UUID.randomUUID(), 7, now.plusSeconds(300), 1, "epoch")
    private val member = Member(7, PlatformRole.REVIEWER, true)
    private val service =
        SessionService(
            repository,
            cache,
            mock(BrowserSessionRepository::class.java),
            AppAccessProperties(),
            sessions,
            mock(PlatformTokenService::class.java),
            mock(RefreshTokenService::class.java),
            AuthProperties(listOf("https://front.example.invalid"), "https://front.example.invalid/callback"),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    @Test
    fun warmMemberUsesCacheButRevokedRedisSessionIsNeverResurrected() {
        given(sessions.session(session.id)).willReturn(session, null)
        given(cache.member(7)).willReturn(member)
        given(sessions.isCurrent(session)).willReturn(true)
        assertEquals(member, service.activeMember(session.id, 7))
        clearInvocations(cache)
        assertNull(service.activeMember(session.id, 7))
        verifyNoInteractions(cache, repository)
    }

    @Test
    fun revokedMemberEpochRejectsSessionBeforeReadingCachedRole() {
        given(sessions.session(session.id)).willReturn(session)
        given(sessions.isCurrent(session)).willReturn(false)
        assertNull(service.activeMember(session.id, 7))
        verifyNoInteractions(repository)
    }

    @Test
    fun privilegedMutationGuardReadsCurrentDatabaseInsteadOfCachedRole() {
        given(sessions.session(session.id)).willReturn(session)
        given(repository.member(7)).willReturn(member.copy(active = false))
        assertFalse(service.isActiveFresh(session.id, 7))
        verifyNoInteractions(cache)
    }
}
