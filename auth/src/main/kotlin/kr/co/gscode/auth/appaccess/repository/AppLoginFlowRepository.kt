package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository.Companion.digest
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository.Companion.randomSecret
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.loginstate.LoginStateCodec
import kr.co.gscode.auth.loginstate.LoginStateType
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** 앱 로그인 흐름 하나. [id]는 앱 주소의 흐름 쿠키 이름과 콜백 state에 쓰는 난수입니다. */
data class AppLoginFlow(
    val id: String,
    val host: String,
    val expiresAt: Instant,
)

/** 로그인 시작이 만드는 값: 인증 주소로 넘길 [state](JWE)와 앱 주소에 둘 흐름 쿠키 값([cookie], JWE). */
data class AppLoginStart(
    val flow: AppLoginFlow,
    val state: String,
    val cookie: String,
)

data class AppLoginCompletion(
    val path: String,
    val identity: BrowserIdentity,
)

/**
 * 앱 주소 로그인 흐름(ADR 0016)입니다. 로그인 전 단계는 서버에 아무것도 저장하지 않습니다(ADR 0060 보완, S15P31A406-600).
 * - 시작: 앱 주소 흐름 쿠키(돌아갈 경로)와 인증 주소로 넘길 state(앱 호스트)를 JWE로 만들어 브라우저에 맡깁니다.
 * - 연결: 중앙 로그인을 확인한 뒤에만 일회용 코드를 Redis에 둡니다. 익명 요청은 Redis에 쓰지 못합니다.
 * - 완료: 같은 브라우저의 흐름 쿠키와 코드가 모두 맞을 때 한 번만 소비합니다.
 */
@Repository
class AppLoginFlowRepository(
    private val redis: StringRedisTemplate,
    private val codec: LoginStateCodec,
    private val clock: Clock,
) {
    private val bind =
        DefaultRedisScript(
            """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'host', ARGV[1], 'code', ARGV[2], 'sid', ARGV[3], 'member', ARGV[4], 'expiry', ARGV[5])
            redis.call('EXPIRE', KEYS[1], ARGV[6])
            return 1
            """.trimIndent(),
            Long::class.java,
        )
    private val consume =
        DefaultRedisScript(
            """
            local v = redis.call('HMGET', KEYS[1], 'host', 'code', 'sid', 'member', 'expiry')
            if not v[2] or v[1] ~= ARGV[1] or v[2] ~= ARGV[2] then return {} end
            redis.call('DEL', KEYS[1])
            return {v[3], v[4], v[5]}
            """.trimIndent(),
            List::class.java,
        )

    fun create(
        host: String,
        path: String,
    ): AppLoginStart {
        val id = LoginStateCodec.randomToken()
        val expiresAt = clock.instant().plus(TTL)
        val state = codec.seal(LoginStateType.APP_FLOW_STATE, mapOf(ID to id, HOST to host), TTL)
        val cookie = codec.seal(LoginStateType.APP_FLOW_COOKIE, mapOf(ID to id, HOST to host, PATH to path), TTL)
        return AppLoginStart(AppLoginFlow(id, host, expiresAt), state, cookie)
    }

    /** 인증 주소가 받은 state를 엽니다. 위조·만료·형식 오류는 400입니다. Redis를 읽지 않습니다. */
    fun find(state: String): AppLoginFlow {
        val opened = codec.open(LoginStateType.APP_FLOW_STATE, state) ?: throw AppAccessFailure(400)
        val id = opened.values[ID]?.takeIf { FLOW_ID.matches(it) } ?: throw AppAccessFailure(400)
        val host = opened.values[HOST]?.takeIf { it.isNotBlank() } ?: throw AppAccessFailure(400)
        return AppLoginFlow(id, host, opened.expiresAt)
    }

    /** 중앙 로그인을 확인한 사용자에게만 일회용 코드를 줍니다. 같은 흐름은 한 번만 연결합니다(409). */
    fun bind(
        flow: AppLoginFlow,
        identity: BrowserIdentity,
    ): String {
        valid(flow.id, FLOW_ID)
        val remaining = Duration.between(clock.instant(), flow.expiresAt).seconds
        if (remaining <= 0) throw AppAccessFailure(400)
        val code = randomSecret()
        if (redis.execute(
                bind,
                listOf(key(flow.id)),
                flow.host,
                digest(code),
                identity.sessionId.toString(),
                identity.memberId.toString(),
                identity.expiresAt.epochSecond.toString(),
                remaining.toString(),
            ) !=
            1L
        ) {
            throw AppAccessFailure(409)
        }
        return code
    }

    /** 앱 주소 콜백: 흐름 쿠키(JWE)의 흐름·호스트가 콜백과 같고, 코드가 맞을 때 한 번만 소비합니다. */
    fun consume(
        id: String,
        code: String,
        cookie: String?,
        host: String,
    ): AppLoginCompletion {
        valid(id, FLOW_ID)
        valid(code, BrowserSessionRepository.SECRET)
        val opened = codec.open(LoginStateType.APP_FLOW_COOKIE, cookie) ?: throw AppAccessFailure(400)
        if (opened.values[ID] != id || opened.values[HOST] != host) throw AppAccessFailure(400)
        val path = opened.values[PATH] ?: throw AppAccessFailure(400)
        val values = redis.execute(consume, listOf(key(id)), host, digest(code)).map { it.toString() }
        if (values.size != 3) throw AppAccessFailure(400)
        return AppLoginCompletion(
            path,
            BrowserIdentity(UUID.fromString(values[0]), values[1].toLong(), Instant.ofEpochSecond(values[2].toLong()), host),
        )
    }

    private fun valid(
        value: String,
        pattern: Regex,
    ) {
        if (!pattern.matches(value)) throw AppAccessFailure(400)
    }

    private fun key(id: String) = "auth:app-flow:" + digest(id)

    companion object {
        /** 로그인 왕복(Entra MFA 포함)을 기다리는 시간입니다. 흐름 쿠키는 브라우저에서 5분 뒤 지워집니다. */
        val TTL: Duration = Duration.ofMinutes(10)

        /** 흐름 ID는 32바이트 난수의 base64url(43자)입니다. 앱 주소 쿠키 이름에 그대로 씁니다. */
        val FLOW_ID = Regex("[A-Za-z0-9_-]{43}")
        private const val ID = "i"
        private const val HOST = "h"
        private const val PATH = "p"
    }
}
