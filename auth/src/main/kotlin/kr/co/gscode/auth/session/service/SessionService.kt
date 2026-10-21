package kr.co.gscode.auth.session.service

import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.token.service.PlatformTokenService
import kr.co.gscode.auth.token.service.RefreshTokenService
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class RefreshGrant(
    val token: String,
    val expiresAt: Instant,
)

data class TokenPair(
    val accessToken: String,
    val expiresIn: Long,
    val refresh: RefreshGrant,
)

@Service
class SessionService(
    private val repository: AuthRepository,
    private val sessions: RedisSessionRepository,
    private val tokens: PlatformTokenService,
    private val refreshTokens: RefreshTokenService,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    @Transactional(timeout = 10)
    fun login(
        subject: String,
        name: String,
        email: String,
        employeeNo: String,
    ): RefreshGrant {
        repository.lockAuthentication()
        val member = repository.provision(subject, name, email, employeeNo)
        if (!member.active) throw BadCredentialsException("Inactive member")
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val expiresAt = now.plus(properties.sessionTimeToLive)
        val session = LoginSession(UUID.randomUUID(), member.id, expiresAt, 1, sessions.currentEpoch(member.id, expiresAt))
        val grant = RefreshGrant(refreshTokens.issue(session, 1), session.expiresAt)
        sessions.create(session)
        return grant
    }

    @Transactional(timeout = 10)
    fun refresh(rawToken: String): TokenPair {
        val identity = refreshTokens.verify(rawToken)
        repository.lockAuthentication()
        val session = sessions.session(identity.sessionId) ?: invalid()
        val now = clock.instant()
        if (session.memberId != identity.memberId || !session.expiresAt.isAfter(now)) invalid()
        val member = repository.member(session.memberId)
        if (member == null ||
            !member.active ||
            !sessions.isCurrent(session) ||
            identity.version >= RefreshTokenService.MAX_VERSION
        ) {
            sessions.revoke(session.id)
            invalid()
        }
        // 서명 실패가 현재 토큰을 소모하지 않도록 발급을 준비한 뒤 원자적으로 회전합니다.
        val access = tokens.issue(member.id, setOf(member.role), session.id, session.expiresAt)
        val next = RefreshGrant(refreshTokens.issue(session, identity.version + 1), session.expiresAt)
        val completedAt = clock.instant()
        val accessExpiresAt = requireNotNull(access.expiresAt)
        if (!accessExpiresAt.isAfter(completedAt) || !identity.expiresAt.isAfter(completedAt)) invalid()
        if (sessions.rotate(session, identity.version, completedAt) != identity.version + 1) invalid()
        val remaining = accessExpiresAt.epochSecond - clock.instant().epochSecond
        if (remaining <= 0) invalid()
        return TokenPair(access.tokenValue, remaining, next)
    }

    fun logout(rawToken: String) {
        val identity = refreshTokens.verify(rawToken)
        val session = sessions.session(identity.sessionId) ?: return
        if (session.memberId == identity.memberId) sessions.revoke(session.id)
    }

    fun isActive(
        sessionId: UUID,
        memberId: Long,
    ): Boolean {
        val session = sessions.session(sessionId) ?: return false
        val member = repository.member(memberId) ?: return false
        return session.memberId == memberId &&
            session.expiresAt.isAfter(clock.instant()) &&
            member.active &&
            sessions.isCurrent(session)
    }

    fun revokeMember(memberId: Long) {
        sessions.revokeMember(memberId, properties.sessionTimeToLive)
    }

    private fun invalid(): Nothing = throw BadCredentialsException("Invalid refresh token")
}
