package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository.Companion.digest
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository.Companion.randomSecret
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

data class AppLoginFlow(
    val host: String,
    val path: String,
)

data class AppLoginCompletion(
    val flow: AppLoginFlow,
    val identity: BrowserIdentity,
)

@Repository
class AppLoginFlowRepository(
    private val redis: StringRedisTemplate,
) {
    private val create =
        DefaultRedisScript(
            """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'host', ARGV[1], 'path', ARGV[2], 'verifier', ARGV[3])
            redis.call('EXPIRE', KEYS[1], 300)
            return 1
            """.trimIndent(),
            Long::class.java,
        )
    private val bind =
        DefaultRedisScript(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            if redis.call('HEXISTS', KEYS[1], 'code') == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'code', ARGV[1], 'sid', ARGV[2], 'member', ARGV[3], 'expiry', ARGV[4])
            return 1
            """.trimIndent(),
            Long::class.java,
        )
    private val consume =
        DefaultRedisScript(
            """
            local v = redis.call('HMGET', KEYS[1], 'host', 'path', 'verifier', 'code', 'sid', 'member', 'expiry')
            if not v[4] or v[1] ~= ARGV[1] or v[3] ~= ARGV[2] or v[4] ~= ARGV[3] then return {} end
            redis.call('DEL', KEYS[1])
            return {v[1], v[2], v[5], v[6], v[7]}
            """.trimIndent(),
            List::class.java,
        )

    fun create(
        host: String,
        path: String,
        verifier: String,
    ): String {
        val state = randomSecret()
        check(redis.execute(create, listOf(key(state)), host, path, digest(verifier)) == 1L)
        return state
    }

    fun find(state: String): AppLoginFlow {
        valid(state)
        val values = redis.opsForHash<String, String>().entries(key(state))
        return AppLoginFlow(values["host"] ?: throw AppAccessFailure(400), values["path"] ?: throw AppAccessFailure(400))
    }

    fun bind(
        state: String,
        identity: BrowserIdentity,
    ): String {
        valid(state)
        val code = randomSecret()
        if (redis.execute(
                bind,
                listOf(key(state)),
                digest(code),
                identity.sessionId.toString(),
                identity.memberId.toString(),
                identity.expiresAt.epochSecond.toString(),
            ) !=
            1L
        ) {
            throw AppAccessFailure(409)
        }
        return code
    }

    fun consume(
        state: String,
        code: String,
        verifier: String,
        host: String,
    ): AppLoginCompletion {
        valid(state)
        valid(code)
        valid(verifier)
        val values = redis.execute(consume, listOf(key(state)), host, digest(verifier), digest(code)).map { it.toString() }
        if (values.size != 5) throw AppAccessFailure(400)
        return AppLoginCompletion(
            AppLoginFlow(values[0], values[1]),
            BrowserIdentity(UUID.fromString(values[2]), values[3].toLong(), Instant.ofEpochSecond(values[4].toLong()), host),
        )
    }

    private fun valid(value: String) {
        if (!BrowserSessionRepository.SECRET.matches(value)) throw AppAccessFailure(400)
    }

    private fun key(state: String) = "auth:app-flow:" + digest(state)
}
