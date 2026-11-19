package kr.co.gscode.auth

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.accesscache.service.MemberMemoryCache
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.BrowserIdentity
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
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.security.oauth2.jwt.Jwt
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
    private val browsers = mock(BrowserSessionRepository::class.java)
    private val sessions = mock(RedisSessionRepository::class.java)
    private val tokens = mock(PlatformTokenService::class.java)
    private val appAccess = AppAccessProperties()
    private val now = Instant.parse("2026-10-21T00:00:00Z")
    private val session = LoginSession(UUID.randomUUID(), 7, now.plusSeconds(300), 1, "epoch")
    private val member = Member(7, PlatformRole.REVIEWER, true)
    private val service =
        SessionService(
            repository,
            cache,
            browsers,
            appAccess,
            sessions,
            tokens,
            mock(RefreshTokenService::class.java),
            AuthProperties(listOf("https://front.example.invalid"), "https://front.example.invalid/callback"),
            Clock.fixed(now, ZoneOffset.UTC),
            // 이 묶음은 매번 DB를 읽는 규칙(캐시 끔)을 확인합니다. 메모리 캐시는 MemberMemoryCacheTests에서 봅니다.
            MemberMemoryCache(AccessCacheProperties(memberTimeToLive = java.time.Duration.ZERO)),
        )

    @Test
    fun activeMemberReadsCurrentDatabaseRoleAndRevokedRedisSessionIsNeverResurrected() {
        given(sessions.session(session.id)).willReturn(session, null)
        given(repository.member(7)).willReturn(member)
        given(sessions.isCurrent(session)).willReturn(true)
        assertEquals(member, service.activeMember(session.id, 7))
        assertNull(service.activeMember(session.id, 7))
        verifyNoInteractions(cache)
    }

    @Test
    fun revokedMemberEpochRejectsSessionBeforeReadingRole() {
        given(sessions.session(session.id)).willReturn(session)
        given(sessions.isCurrent(session)).willReturn(false)
        assertNull(service.activeMember(session.id, 7))
        verifyNoInteractions(repository, cache)
    }

    @Test
    fun inactiveMemberInDatabaseIsRejected() {
        given(sessions.session(session.id)).willReturn(session)
        given(sessions.isCurrent(session)).willReturn(true)
        given(repository.member(7)).willReturn(member.copy(active = false))
        assertNull(service.activeMember(session.id, 7))
        verifyNoInteractions(cache)
    }

    /** 권한 캐시(Redis)에 무엇이 들어 있든 브라우저 세션으로 받는 플랫폼 JWT 역할은 DB의 현재 역할입니다(S15P31A406-548). */
    @Test
    fun browserAccessIssuesPlatformTokenWithCurrentDatabaseRole() {
        given(browsers.find("browser-token", appAccess.authHost))
            .willReturn(BrowserIdentity(session.id, 7, session.expiresAt, appAccess.authHost))
        given(sessions.session(session.id)).willReturn(session)
        given(sessions.isCurrent(session)).willReturn(true)
        given(repository.member(7)).willReturn(Member(7, PlatformRole.DEVELOPER, true))
        given(tokens.issue(7, setOf(PlatformRole.DEVELOPER), session.id, session.expiresAt)).willReturn(
            Jwt
                .withTokenValue("developer-token")
                .header("alg", "none")
                .subject("7")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .build(),
        )
        assertEquals("developer-token", service.browserAccess("browser-token").accessToken)
        verifyNoInteractions(cache)
    }

    @Test
    fun privilegedMutationGuardReadsCurrentDatabaseInsteadOfCachedRole() {
        given(sessions.session(session.id)).willReturn(session)
        given(repository.member(7)).willReturn(member.copy(active = false))
        assertFalse(service.isActiveFresh(session.id, 7))
        verifyNoInteractions(cache)
    }
}
