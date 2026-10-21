package kr.co.gscode.auth.mcp

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Duration
import java.util.UUID

/**
 * 연결마다 리프레시 토큰 버전을 Redis에 둡니다. 로그인 세션의 리프레시 토큰과 같은 방식입니다.
 * 리프레시 토큰에는 연결 ID와 버전이 들어 있고, 지금 버전과 같은 토큰만 쓸 수 있습니다. 쓰면 버전이 1 오르고,
 * 키의 수명([McpOAuthProperties.idleTimeToLive])도 다시 시작합니다. 키가 사라지면(미사용·연결 해제) 그 연결의 토큰은 모두 무효입니다.
 */
@Repository
class McpTokenVersions(
    private val redis: StringRedisTemplate,
) {
    /**
     * 기대한 버전이면 1 올리고 새 버전을, 키가 없거나 동시에 다른 갱신이 먼저 끝났으면 0을 돌려줍니다.
     * 이미 지나간 버전(쓰고 버린 토큰)이면 토큰이 새 나간 것으로 보고 키를 지운 뒤 -1을 돌려줍니다.
     */
    private val rotateScript =
        DefaultRedisScript(
            """
            local current = redis.call('GET', KEYS[1])
            if not current then return 0 end
            local expected = tonumber(ARGV[1])
            current = tonumber(current)
            if expected < current then redis.call('DEL', KEYS[1]); return -1 end
            if expected ~= current then return 0 end
            local next = redis.call('INCR', KEYS[1])
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            return next
            """.trimIndent(),
            Long::class.java,
        )

    fun create(
        connectionId: UUID,
        ttl: Duration,
    ): Boolean = redis.opsForValue().setIfAbsent(McpRedisKeys.version(connectionId.toString()), FIRST_VERSION.toString(), ttl) == true

    fun current(connectionId: UUID): Long? = redis.opsForValue().get(McpRedisKeys.version(connectionId.toString()))?.toLongOrNull()

    fun rotate(
        connectionId: UUID,
        expectedVersion: Long,
        ttl: Duration,
    ): Long =
        redis.execute(
            rotateScript,
            listOf(McpRedisKeys.version(connectionId.toString())),
            expectedVersion.toString(),
            ttl.seconds.toString(),
        ) ?: 0L

    fun delete(connectionIds: Collection<UUID>) {
        if (connectionIds.isNotEmpty()) redis.delete(connectionIds.map { McpRedisKeys.version(it.toString()) })
    }

    companion object {
        const val FIRST_VERSION = 1L
    }
}
