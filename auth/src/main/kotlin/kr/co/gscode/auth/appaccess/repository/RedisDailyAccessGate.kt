package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.appaccess.service.AppAccessRecord
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository

@Repository
class RedisDailyAccessGate(
    private val redis: StringRedisTemplate,
) {
    private val acquireScript =
        DefaultRedisScript(
            """
            local previous = redis.call('HGET', KEYS[1], 'requested_at')
            if previous and tonumber(ARGV[1]) - tonumber(previous) < 300000 then return 0 end
            redis.call('HSET', KEYS[1], 'requested_at', ARGV[1], 'token', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], 300000)
            return 1
            """.trimIndent(),
            Long::class.java,
        )

    private val releaseScript =
        DefaultRedisScript(
            "if redis.call('HGET', KEYS[1], 'token') == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0",
            Long::class.java,
        )

    fun acquire(
        record: AppAccessRecord,
        token: String,
    ): Boolean = redis.execute(acquireScript, listOf(key(record)), record.accessedAt.toEpochMilli().toString(), token) == 1L

    fun release(
        record: AppAccessRecord,
        token: String,
    ) {
        redis.execute(releaseScript, listOf(key(record)), token)
    }

    internal fun key(record: AppAccessRecord): String =
        "auth:daily-access:${record.access.appId}:${record.access.environment}:${record.access.memberId}:${record.accessDate}"
}
