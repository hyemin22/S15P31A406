package kr.co.gscode.auth.session.repository

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

data class LoginSession(
    val id: UUID,
    val memberId: Long,
    val expiresAt: Instant,
    val version: Long,
    val authVersion: Long = 1,
)

@Repository
class RedisSessionRepository(
    private val redis: StringRedisTemplate,
) {
    private val createScript =
        DefaultRedisScript(
            """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'memberId', ARGV[1], 'expiresAt', ARGV[2], 'version', '1', 'authVersion', ARGV[3])
            redis.call('EXPIREAT', KEYS[1], ARGV[2])
            return 1
            """.trimIndent(),
            Long::class.java,
        )
    private val rotateScript =
        DefaultRedisScript(
            """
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

    fun create(session: LoginSession) {
        check(
            redis.execute(
                createScript,
                listOf(key(session.id)),
                session.memberId.toString(),
                session.expiresAt.epochSecond.toString(),
                session.authVersion.toString(),
            ) ==
                1L,
        )
    }

    fun session(id: UUID): LoginSession? {
        val values = redis.opsForHash<String, String>().entries(key(id))
        if (values.isEmpty()) return null
        return LoginSession(
            id,
            values.getValue("memberId").toLong(),
            Instant.ofEpochSecond(values.getValue("expiresAt").toLong()),
            values.getValue("version").toLong(),
            values["authVersion"]?.toLongOrNull() ?: return null,
        )
    }

    fun rotate(
        session: LoginSession,
        expectedVersion: Long,
        now: Instant,
    ): Long =
        redis.execute(
            rotateScript,
            listOf(key(session.id)),
            session.memberId.toString(),
            expectedVersion.toString(),
            now.epochSecond.toString(),
        )

    fun revoke(id: UUID) {
        redis.delete(key(id))
    }

    private fun key(id: UUID) = "auth:session:$id"
}
