package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.mcp.McpOAuthProperties
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.session.repository.Member
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.config.JwtConfiguration
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.auth.token.service.PlatformTokenService
import kr.co.gscode.auth.token.service.RefreshIdentity
import kr.co.gscode.auth.token.service.RefreshTokenService
import kr.co.gscode.common.auth.PlatformRole
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.mock.env.MockEnvironment
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TokenLifecycleTests {
    @Test
    fun `액세스 토큰 기본 수명은 플랫폼·MCP 모두 5분이다`() {
        // 배포·운영은 세션을 확인하지 않으므로 폐기된 세션의 토큰이 통과하는 시간을 5분으로 줄였다(S15P31A406-551, ADR 0006).
        assertEquals(Duration.ofMinutes(5), JwtProperties("https://issuer.example.invalid", "test").timeToLive)
        assertEquals(Duration.ofMinutes(5), McpOAuthProperties().accessTokenTimeToLive)
    }

    @Test
    fun `발급 처리에 걸린 시간을 제외한 실제 액세스 만료 시간을 반환한다`() {
        val clock = MutableClock(Instant.parse("2026-10-19T00:00:00Z"))
        val session = LoginSession(UUID.randomUUID(), 1, clock.instant().plusSeconds(120), 1)
        val members = mock(AuthRepository::class.java)
        val sessions = mock(RedisSessionRepository::class.java)
        val refresh = mock(RefreshTokenService::class.java)
        val properties = JwtProperties("https://issuer.example.invalid", "test")
        val jwt = JwtConfiguration()
        val tokens = PlatformTokenService(jwt.jwtEncoder(jwt.localSigningKey(properties)), properties, clock)
        `when`(refresh.verify("refresh")).thenReturn(RefreshIdentity(session.id, 1, 1, session.expiresAt))
        `when`(sessions.session(session.id)).thenReturn(session)
        `when`(sessions.isCurrent(session)).thenReturn(true)
        `when`(members.member(1)).thenReturn(Member(1, PlatformRole.DEVELOPER, true))
        doAnswer {
            clock.advance(Duration.ofSeconds(5))
            "next-refresh"
        }.`when`(refresh).issue(session, 2)
        `when`(sessions.rotate(session, 1, clock.instant().plusSeconds(5))).thenReturn(2)
        val service =
            SessionService(
                members,
                mock(kr.co.gscode.auth.accesscache.service.AccessCacheService::class.java),
                mock(BrowserSessionRepository::class.java),
                AppAccessProperties(),
                sessions,
                tokens,
                refresh,
                AuthProperties(listOf("https://front.example.invalid"), "https://front.example.invalid/callback"),
                clock,
                kr.co.gscode.auth.accesscache.service.MemberMemoryCache(
                    kr.co.gscode.auth.accesscache.config
                        .AccessCacheProperties(),
                ),
            )
        assertEquals(115L, service.refresh("refresh").expiresIn)
    }

    @Test
    fun `회원 조회 중 세션이 만료되면 서버 오류 대신 인증 실패로 처리한다`() {
        val clock = MutableClock(Instant.parse("2026-10-19T00:00:00Z"))
        val session = LoginSession(UUID.randomUUID(), 1, clock.instant().plusSeconds(1), 1)
        val members = mock(AuthRepository::class.java)
        val sessions = mock(RedisSessionRepository::class.java)
        val refresh = mock(RefreshTokenService::class.java)
        val properties = JwtProperties("https://issuer.example.invalid", "test")
        val jwt = JwtConfiguration()
        val tokens = PlatformTokenService(jwt.jwtEncoder(jwt.localSigningKey(properties)), properties, clock)
        `when`(refresh.verify("refresh")).thenReturn(RefreshIdentity(session.id, 1, 1, session.expiresAt))
        `when`(sessions.session(session.id)).thenReturn(session)
        `when`(sessions.isCurrent(session)).thenReturn(true)
        doAnswer {
            clock.advance(Duration.ofSeconds(2))
            Member(1, PlatformRole.DEVELOPER, true)
        }.`when`(members).member(1)
        val service =
            SessionService(
                members,
                mock(kr.co.gscode.auth.accesscache.service.AccessCacheService::class.java),
                mock(BrowserSessionRepository::class.java),
                AppAccessProperties(),
                sessions,
                tokens,
                refresh,
                AuthProperties(listOf("https://front.example.invalid"), "https://front.example.invalid/callback"),
                clock,
                kr.co.gscode.auth.accesscache.service.MemberMemoryCache(
                    kr.co.gscode.auth.accesscache.config
                        .AccessCacheProperties(),
                ),
            )
        assertFailsWith<BadCredentialsException> { service.refresh("refresh") }
    }
}

private fun JwtConfiguration.localSigningKey(properties: JwtProperties) =
    signingKey(properties, DefaultResourceLoader(), MockEnvironment().apply { setActiveProfiles("local") })

private class MutableClock(
    private var current: Instant,
) : Clock() {
    fun advance(duration: Duration) {
        current = current.plus(duration)
    }

    override fun instant(): Instant = current

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
}
