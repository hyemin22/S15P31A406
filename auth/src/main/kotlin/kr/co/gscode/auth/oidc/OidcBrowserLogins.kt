package kr.co.gscode.auth.oidc

import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.loginstate.LoginStateCodec
import kr.co.gscode.auth.loginstate.LoginStateType
import kr.co.gscode.auth.session.service.BrowserLoginGrant
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Entra 로그인이 성공한 뒤에만 Redis에 씁니다(ADR 0059). 로그인 전 단계는 쿠키(JWE)만 쓰므로 익명 요청이 Redis를 채우지 못합니다.
 * - 로그인 진행 쿠키 한 개는 한 번만 성공시킵니다(재사용 거부).
 * - 같은 브라우저의 여러 탭이 동시에 로그인을 마치면 SET NX 잠금으로 줄을 세워 브라우저 토큰 하나를 같이 씁니다.
 *   Redis에는 토큰 원문 대신 JWE로 암호화한 값만 둡니다.
 */
@Component
class OidcBrowserLogins(
    private val redis: StringRedisTemplate,
    private val codec: LoginStateCodec,
) {
    private val release =
        DefaultRedisScript(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0",
            Long::class.java,
        )

    /** 이 로그인 진행 쿠키로 처음 성공하면 true입니다. 표시는 쿠키가 만료될 때까지만 남깁니다. */
    fun claim(
        state: String,
        remaining: Duration,
    ): Boolean {
        if (remaining.isNegative || remaining.isZero) return false
        return redis.opsForValue().setIfAbsent(USED_PREFIX + digest(state), "1", remaining) == true
    }

    /**
     * [browserId]가 같은 로그인은 하나씩 처리하고, 먼저 끝난 로그인의 브라우저 토큰을 다음 로그인에 넘깁니다.
     * 잠금을 [LOCK_WAIT] 안에 얻지 못하면 기다리지 않고 진행합니다(최악이면 브라우저 세션이 하나 더 생깁니다).
     */
    fun login(
        browserId: String?,
        cookieToken: String?,
        login: (String?) -> BrowserLoginGrant,
    ): BrowserLoginGrant {
        if (browserId == null) return login(cookieToken)
        val id = digest(browserId)
        val lock = LOCK_PREFIX + id
        val owner = BrowserSessionRepository.randomSecret()
        val deadline = System.nanoTime() + LOCK_WAIT.toNanos()
        var locked: Boolean
        while (true) {
            locked = redis.opsForValue().setIfAbsent(lock, owner, LOCK_TTL) == true
            if (locked || System.nanoTime() - deadline >= 0) break
            Thread.sleep(LOCK_POLL.toMillis())
        }
        try {
            val stored = redis.opsForValue().get(TOKEN_PREFIX + id)?.let { codec.open(LoginStateType.BROWSER_REUSE, it) }
            val grant = login(stored?.values?.get(TOKEN_CLAIM) ?: cookieToken)
            redis.opsForValue().set(
                TOKEN_PREFIX + id,
                codec.seal(LoginStateType.BROWSER_REUSE, mapOf(TOKEN_CLAIM to grant.browserToken), REUSE_TTL),
                REUSE_TTL,
            )
            return grant
        } finally {
            if (locked) redis.execute(release, listOf(lock), owner)
        }
    }

    private fun digest(value: String) = BrowserSessionRepository.digest(value)

    companion object {
        private const val USED_PREFIX = "auth:oidc-used:"
        private const val LOCK_PREFIX = "auth:oidc-browser-lock:"
        private const val TOKEN_PREFIX = "auth:oidc-browser:"
        private const val TOKEN_CLAIM = "t"
        private val LOCK_TTL: Duration = Duration.ofSeconds(15)
        private val LOCK_WAIT: Duration = Duration.ofSeconds(5)
        private val LOCK_POLL: Duration = Duration.ofMillis(50)

        /** 로그인 진행 쿠키 수명과 같습니다. 이 안에 끝나는 다른 탭의 로그인이 같은 브라우저 토큰을 씁니다. */
        private val REUSE_TTL: Duration = ConcurrentOidcRequestRepository.TTL
    }
}
