package kr.co.gscode.auth.accesscache.repository

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Duration
import java.util.UUID

enum class AccessCacheKind(
    val value: String,
) {
    APPS("apps"),
    MEMBERS("members"),
}

data class AccessCacheEntry(
    val generation: String,
    val value: String?,
)

@Repository
class RedisAccessCacheStore(
    private val redis: StringRedisTemplate,
) {
    private val readScript =
        DefaultRedisScript(
            readLua("KEYS[1]", "KEYS[2]", "KEYS[3]", "ARGV[1]", "ARGV[2]", "ARGV[3] == '1'") + "\n" +
                """
                if fields[1] == generation and fields[2] then return {generation, fields[2]} end
                return {generation, ''}
                """.trimIndent(),
            List::class.java,
        )

    private val writeScript =
        DefaultRedisScript(
            """
            if (redis.call('GET', KEYS[1]) or '0') ~= ARGV[1] then return 0 end
            if redis.call('GET', KEYS[3]) ~= ARGV[2] then return 0 end
            redis.call('HSET', KEYS[2], 'generation', ARGV[1], 'value', ARGV[3])
            redis.call('PEXPIRE', KEYS[2], ARGV[4])
            return 1
            """.trimIndent(),
            Long::class.java,
        )

    private val unlockScript =
        DefaultRedisScript(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return 0
            """.trimIndent(),
            Long::class.java,
        )

    fun read(
        kind: AccessCacheKind,
        key: String,
        now: Long,
        track: Boolean = true,
    ): AccessCacheEntry {
        val values =
            redis.execute(
                readScript,
                listOf(generationKey(kind), dataKey(kind, key), hotKey(kind)),
                key,
                now.toString(),
                if (track) "1" else "0",
            )
        check(values.size == 2)
        return AccessCacheEntry(values[0].toString(), values[1].toString().takeIf { it.isNotEmpty() })
    }

    fun lock(
        kind: AccessCacheKind,
        key: String,
        token: String,
    ): Boolean = redis.opsForValue().setIfAbsent(lockKey(kind, key), token, Duration.ofSeconds(5)) == true

    fun write(
        kind: AccessCacheKind,
        key: String,
        generation: String,
        token: String,
        value: String,
        ttl: Duration,
    ): Boolean =
        redis.execute(
            writeScript,
            listOf(generationKey(kind), dataKey(kind, key), lockKey(kind, key)),
            generation,
            token,
            value,
            ttl.toMillis().toString(),
        ) ==
            1L

    fun unlock(
        kind: AccessCacheKind,
        key: String,
        token: String,
    ) {
        redis.execute(unlockScript, listOf(lockKey(kind, key)), token)
    }

    /** 세대를 난수로 바꾸므로 지연된 DB 조회가 이전 값을 다시 채울 수 없습니다. */
    fun invalidate(kind: AccessCacheKind) {
        redis.opsForValue().set(generationKey(kind), UUID.randomUUID().toString())
    }

    /** 값과 로딩 잠금을 함께 지워 진행 중인 이전 조회의 재저장도 막습니다. */
    fun invalidateMember(id: Long) {
        redis.delete(listOf(dataKey(AccessCacheKind.MEMBERS, id.toString()), lockKey(AccessCacheKind.MEMBERS, id.toString())))
    }

    fun beginRefreshCycle(interval: Duration): Boolean =
        redis.opsForValue().setIfAbsent("auth:{access-cache}:refresh-cycle", UUID.randomUUID().toString(), interval) == true

    fun hotKeys(
        kind: AccessCacheKind,
        now: Long,
    ): Set<String> {
        redis.opsForZSet().removeRangeByScore(hotKey(kind), Double.NEGATIVE_INFINITY, (now - 300_000).toDouble())
        return redis.opsForZSet().reverseRange(hotKey(kind), 0, 511).orEmpty()
    }

    internal fun generationKey(kind: AccessCacheKind) = "auth:{access-cache}:" + kind.value + ":generation"

    internal fun dataKey(
        kind: AccessCacheKind,
        key: String,
    ) = "auth:{access-cache}:" + kind.value + ":data:" + dataVersion(kind) + key

    /**
     * 캐시에 넣는 값의 형식이 바뀌면 버전을 올려, 이전 형식의 값을 새 형식으로 읽지 않게 합니다.
     * 앱은 공개 범위(`accessScope`, v3), 회원은 부서(`department`, v2)를 더했습니다(S15P31A406-418).
     */
    private fun dataVersion(kind: AccessCacheKind) =
        when (kind) {
            AccessCacheKind.APPS -> "v3:"
            AccessCacheKind.MEMBERS -> "v2:"
        }

    private fun lockKey(
        kind: AccessCacheKind,
        key: String,
    ) = "auth:{access-cache}:" + kind.value + ":lock:" + key

    internal fun hotKey(kind: AccessCacheKind) = "auth:{access-cache}:" + kind.value + ":hot"

    internal companion object {
        /**
         * 캐시 값 하나를 읽는 Lua 조각입니다. `generation`과 `fields`(값의 세대, 값)를 남깁니다.
         * 판정 경로의 묶음 읽기([kr.co.gscode.auth.appaccess.repository.AppAccessSnapshotRepository])도 같은 조각을 써서
         * 세대 비교와 사용 기록 규칙이 한곳에만 있게 합니다(S15P31A406-598).
         */
        fun readLua(
            generationKey: String,
            dataKey: String,
            hotKey: String,
            member: String,
            now: String,
            track: String,
        ) = """
            local generation = redis.call('GET', $generationKey) or '0'
            local fields = redis.call('HMGET', $dataKey, 'generation', 'value')
            if ($track) and fields[1] == generation and fields[2] and fields[2] ~= '__missing__' then
                -- 여러 인증 서버의 동시 요청도 같은 항목은 30초에 한 번만 기록합니다.
                local lastUsed = redis.call('ZSCORE', $hotKey, $member)
                if not lastUsed or tonumber($now) - tonumber(lastUsed) >= 30000 then
                    redis.call('ZADD', $hotKey, $now, $member)
                    redis.call('EXPIRE', $hotKey, 300)
                    redis.call('ZREMRANGEBYRANK', $hotKey, 0, -513)
                end
            end
            """.trimIndent()
    }
}
