package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.session.repository.LoginSession
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Repository
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class BrowserIdentity(
    val sessionId: UUID,
    val memberId: Long,
    val expiresAt: Instant,
    val host: String,
)

/** 원문 자격 증명은 Redis에 보관하지 않습니다. 모든 하위 쿠키는 같은 로그인 세션을 참조합니다. */
@Repository
class BrowserSessionRepository(
    private val redis: StringRedisTemplate,
    private val clock: Clock,
) {
    fun create(
        session: LoginSession,
        host: String,
    ): String = create(BrowserIdentity(session.id, session.memberId, session.expiresAt, host))

    fun create(identity: BrowserIdentity): String {
        val ttl = Duration.between(clock.instant(), identity.expiresAt)
        if (ttl.isNegative || ttl.isZero) {
            throw org.springframework.security.authentication
                .BadCredentialsException("브라우저 세션이 만료되었습니다.")
        }
        val token = randomSecret()
        check(
            redis.opsForValue().setIfAbsent(
                key(token),
                listOf(identity.sessionId, identity.memberId, identity.expiresAt.epochSecond, identity.host).joinToString("\n"),
                ttl,
            ) ==
                true,
        )
        return token
    }

    fun find(
        token: String?,
        host: String,
    ): BrowserIdentity? {
        if (token == null || !SECRET.matches(token)) return null
        return parse(redis.opsForValue().get(key(token)), host)
    }

    /** Redis에 저장한 값([create])을 [host]의 아직 만료되지 않은 세션으로 읽습니다. 판정 경로의 묶음 읽기도 같은 규칙을 씁니다. */
    fun parse(
        value: String?,
        host: String,
    ): BrowserIdentity? {
        val parts = value?.split('\n') ?: return null
        if (parts.size != 4 || parts[3] != host) return null
        val identity = BrowserIdentity(UUID.fromString(parts[0]), parts[1].toLong(), Instant.ofEpochSecond(parts[2].toLong()), parts[3])
        return identity.takeIf { it.expiresAt.isAfter(clock.instant()) }
    }

    fun key(token: String) = "auth:browser:" + digest(token)

    companion object {
        val SECRET = Regex("[a-f0-9]{64}")
        private val random = SecureRandom()

        fun randomSecret(): String = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        fun digest(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") {
                "%02x".format(it)
            }
    }
}
