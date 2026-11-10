package kr.co.gscode.auth.session.repository

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class LoginSession(
    val id: UUID,
    val memberId: Long,
    val expiresAt: Instant,
    val version: Long,
    val epoch: String = "",
)

@Repository
class RedisSessionRepository(
    private val redis: StringRedisTemplate,
) {
    private val epochScript =
        DefaultRedisScript(
            """
            local epoch = redis.call('GET', KEYS[1])
            if not epoch then
                epoch = ARGV[1]
                redis.call('SET', KEYS[1], epoch)
            end
            if redis.call('EXPIRETIME', KEYS[1]) < tonumber(ARGV[2]) then
                redis.call('EXPIREAT', KEYS[1], ARGV[2])
            end
            return epoch
            """.trimIndent(),
            String::class.java,
        )
    private val createScript =
        DefaultRedisScript(
            """
            if redis.call('GET', KEYS[2]) ~= ARGV[3] then return 0 end
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'memberId', ARGV[1], 'expiresAt', ARGV[2], 'version', '1', 'epoch', ARGV[3])
            if ARGV[4] == '1' then redis.call('HSET', KEYS[1], 'onboardingPending', '1') end
            redis.call('EXPIREAT', KEYS[1], ARGV[2])
            return 1
            """.trimIndent(),
            Long::class.java,
        )
    private val rotateScript =
        DefaultRedisScript(
            """
            if redis.call('GET', KEYS[2]) ~= ARGV[4] then return 0 end
            local values = redis.call('HMGET', KEYS[1], 'memberId', 'expiresAt', 'version')
            if not values[1] or values[1] ~= ARGV[1] then return 0 end
            if tonumber(values[2]) <= tonumber(ARGV[3]) then redis.call('DEL', KEYS[1]); return 0 end
            local expected = tonumber(ARGV[2])
            local current = tonumber(values[3])
            if expected < current then redis.call('DEL', KEYS[1]); return -1 end
            if expected ~= current then return 0 end
            return redis.call('HINCRBY', KEYS[1], 'version', 1)
            """.trimIndent(),
            Long::class.java,
        )

    fun currentEpoch(
        memberId: Long,
        expiresAt: Instant,
    ): String =
        requireNotNull(
            redis.execute(epochScript, listOf(memberKey(memberId)), UUID.randomUUID().toString(), expiresAt.epochSecond.toString()),
        )

    fun isCurrent(session: LoginSession): Boolean = redis.opsForValue().get(memberKey(session.memberId)) == session.epoch

    fun revokeMember(
        memberId: Long,
        ttl: Duration,
    ) {
        redis.opsForValue().set(memberKey(memberId), UUID.randomUUID().toString(), ttl)
    }

    private val consumeOnboardingScript =
        DefaultRedisScript(
            """
            if redis.call('HGET', KEYS[1], 'memberId') ~= ARGV[1] then return 0 end
            return redis.call('HDEL', KEYS[1], 'onboardingPending')
            """.trimIndent(),
            Long::class.java,
        )

    fun create(
        session: LoginSession,
        newlyRegistered: Boolean = false,
    ) {
        check(
            redis.execute(
                createScript,
                listOf(key(session.id), memberKey(session.memberId)),
                session.memberId.toString(),
                session.expiresAt.epochSecond.toString(),
                session.epoch,
                if (newlyRegistered) "1" else "0",
            ) ==
                1L,
        )
    }

    /** 포털에 아직 전달하지 않은 가입 신호만 소비합니다. 완료 이력은 브라우저에만 둡니다. */
    fun consumeOnboarding(
        sessionId: UUID,
        memberId: Long,
    ): Boolean = redis.execute(consumeOnboardingScript, listOf(key(sessionId)), memberId.toString()) == 1L

    fun session(id: UUID): LoginSession? {
        val values = redis.opsForHash<String, String>().entries(key(id))
        if (values.isEmpty()) return null
        return LoginSession(
            id,
            values.getValue("memberId").toLong(),
            Instant.ofEpochSecond(values.getValue("expiresAt").toLong()),
            values.getValue("version").toLong(),
            values["epoch"]?.takeIf { it.isNotBlank() } ?: return null,
        )
    }

    fun rotate(
        session: LoginSession,
        expectedVersion: Long,
        now: Instant,
    ): Long =
        redis.execute(
            rotateScript,
            listOf(key(session.id), memberKey(session.memberId)),
            session.memberId.toString(),
            expectedVersion.toString(),
            now.epochSecond.toString(),
            session.epoch,
        )

    fun revoke(id: UUID) {
        redis.delete(key(id))
    }

    private fun memberKey(id: Long) = "auth:member:$id:epoch"

    private fun key(id: UUID) = "auth:session:$id"
}
