package kr.co.gscode.auth.session.service

import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.accesscache.service.MemberMemoryCache
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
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
    val browserToken: String? = null,
)

data class BrowserLoginGrant(
    val browserToken: String,
    val expiresAt: Instant,
    val refresh: RefreshGrant? = null,
    val newMemberId: Long? = null,
)

data class BrowserAccessGrant(
    val accessToken: String,
    val expiresIn: Long,
    val newMemberId: Long? = null,
)

data class TokenPair(
    val accessToken: String,
    val expiresIn: Long,
    val refresh: RefreshGrant,
)

@Service
class SessionService(
    private val repository: AuthRepository,
    private val cache: AccessCacheService,
    private val browsers: BrowserSessionRepository,
    private val appAccess: AppAccessProperties,
    private val sessions: RedisSessionRepository,
    private val tokens: PlatformTokenService,
    private val refreshTokens: RefreshTokenService,
    private val properties: AuthProperties,
    private val clock: Clock,
    private val memberMemory: MemberMemoryCache,
) {
    @Transactional(timeout = 10)
    fun login(
        subject: String,
        name: String,
        email: String,
        employeeNo: String? = null,
        department: String? = null,
    ): RefreshGrant = createGrant(provisionMember(subject, name, email, employeeNo, department).id)

    @Transactional(timeout = 10)
    fun browserLogin(
        subject: String,
        name: String,
        email: String,
        existingBrowserToken: String?,
        employeeNo: String? = null,
        department: String? = null,
    ): BrowserLoginGrant {
        val member = provisionMember(subject, name, email, employeeNo, department)
        val previous = browsers.find(existingBrowserToken, appAccess.authHost)
        if (previous != null) {
            val session = sessions.session(previous.sessionId)
            if (session != null &&
                previous.memberId == member.id &&
                session.memberId == member.id &&
                sessions.isCurrent(session) &&
                session.expiresAt.isAfter(clock.instant())
            ) {
                // 재사용하는 SSO 응답은 회전 중인 Refresh 쿠키를 다시 발급하거나 덮어쓰지 않습니다.
                return BrowserLoginGrant(requireNotNull(existingBrowserToken), session.expiresAt)
            }
            sessions.revoke(previous.sessionId)
        }
        val grant = createGrant(member.id, member.newlyRegistered)
        return BrowserLoginGrant(requireNotNull(grant.browserToken), grant.expiresAt, grant, member.id.takeIf { member.newlyRegistered })
    }

    private fun provisionMember(
        subject: String,
        name: String,
        email: String,
        employeeNo: String?,
        department: String?,
    ): kr.co.gscode.auth.session.repository.Member {
        repository.lockAuthentication()
        val member = repository.provision(subject, name, email, employeeNo, department)
        cache.invalidateMemberAfterCommit(member.id)
        if (!member.active) throw BadCredentialsException("Inactive member")
        return member
    }

    private fun createGrant(
        memberId: Long,
        newlyRegistered: Boolean = false,
    ): RefreshGrant {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val expiresAt = now.plus(properties.sessionTimeToLive)
        val session = LoginSession(UUID.randomUUID(), memberId, expiresAt, 1, sessions.currentEpoch(memberId, expiresAt))
        val grant = RefreshGrant(refreshTokens.issue(session, 1), session.expiresAt)
        sessions.create(session, newlyRegistered)
        return grant.copy(browserToken = browsers.create(session, appAccess.authHost))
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

    fun browserAccess(
        rawToken: String?,
        includeOnboarding: Boolean = false,
    ): BrowserAccessGrant {
        val identity = browsers.find(rawToken, appAccess.authHost) ?: invalid()
        val member = activeMember(identity.sessionId, identity.memberId) ?: invalid()
        val access = tokens.issue(member.id, setOf(member.role), identity.sessionId, identity.expiresAt)
        val remaining = requireNotNull(access.expiresAt).epochSecond - clock.instant().epochSecond
        if (remaining <= 0) invalid()
        val newMemberId = member.id.takeIf { includeOnboarding && sessions.consumeOnboarding(identity.sessionId, member.id) }
        return BrowserAccessGrant(access.tokenValue, remaining, newMemberId)
    }

    fun logoutBrowser(rawToken: String?) = logoutBrowser(rawToken, appAccess.authHost)

    /** 브라우저 쿠키가 가리키는 로그인 세션을 끝냅니다. 앱 주소의 쿠키는 그 앱 호스트([host])로 찾습니다. */
    fun logoutBrowser(
        rawToken: String?,
        host: String,
    ) {
        val identity = browsers.find(rawToken, host) ?: return
        sessions.revoke(identity.sessionId)
    }

    fun logout(rawToken: String) {
        val identity = refreshTokens.verify(rawToken)
        val session = sessions.session(identity.sessionId) ?: return
        if (session.memberId == identity.memberId) sessions.revoke(session.id)
    }

    fun isActive(
        sessionId: UUID,
        memberId: Long,
    ): Boolean = activeMember(sessionId, memberId) != null

    /**
     * 로그인 세션이 살아 있는 회원을 DB의 역할·활성 여부·부서로 돌려줍니다.
     * 플랫폼 JWT 발급과 앱 접근 판정이 이 값을 쓰므로 Redis 권한 캐시를 거치지 않습니다(S15P31A406-548).
     * DB 값은 pod 메모리에 짧게(기본 1초) 둡니다. 변경 알림·역할 변경이 바로 지우고, 알림이 없어도 그 시간이 지나면 다시 읽습니다(ADR 0059).
     */
    fun activeMember(
        sessionId: UUID,
        memberId: Long,
    ): kr.co.gscode.auth.session.repository.Member? {
        val session = sessions.session(sessionId) ?: return null
        return activeMember(session, memberId) { sessions.isCurrent(session) }
    }

    /** 앱 요청 판정이 로그인 세션과 회원 세대를 다른 Redis 값과 한 번에 읽은 뒤 같은 규칙으로 확인합니다(S15P31A406-598). */
    fun activeMember(
        session: LoginSession?,
        memberId: Long,
        memberEpoch: String?,
    ): kr.co.gscode.auth.session.repository.Member? =
        session?.let { activeMember(it, memberId) { RedisSessionRepository.isCurrent(it, memberEpoch) } }

    private fun activeMember(
        session: LoginSession,
        memberId: Long,
        isCurrent: () -> Boolean,
    ): kr.co.gscode.auth.session.repository.Member? {
        if (session.memberId != memberId || !session.expiresAt.isAfter(clock.instant())) return null
        if (!isCurrent()) return null
        return memberMemory.get(memberId, repository::member)?.takeIf { it.id == memberId && it.active }
    }

    /** 역할 변경 같은 쓰기 작업은 캐시를 사용하지 않고 현재 DB 권한을 확인합니다. */
    fun isActiveFresh(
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

    /**
     * 브라우저 세션 쿠키로 로그인한 회원을 찾습니다. 토큰을 발급하지 않으므로 MCP 인가 화면처럼 쿠키로 사람만 확인할 때 씁니다.
     * 끝난 세션, 비활성 회원, 역할이 바뀐 회원의 쿠키는 받지 않습니다.
     */
    fun browserMember(rawToken: String?): Long? {
        val identity = browsers.find(rawToken, appAccess.authHost) ?: return null
        return activeMember(identity.sessionId, identity.memberId)?.id
    }

    fun revokeMember(memberId: Long) {
        sessions.revokeMember(memberId, properties.sessionTimeToLive)
    }

    private fun invalid(): Nothing = throw BadCredentialsException("Invalid refresh token")
}
