package kr.co.gscode.auth.appaccess.repository

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.repository.AccessCacheEntry
import kr.co.gscode.auth.accesscache.repository.AccessCacheKind
import kr.co.gscode.auth.accesscache.repository.RedisAccessCacheStore
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Clock

/**
 * 앱 요청 판정 한 번에 필요한 Redis 값입니다. 각 값은 따로 읽을 때와 같은 규칙으로 해석했습니다.
 * [app]이 null이면 Redis 안의 사전 검사(세션 구조·세대)를 통과하지 못해 앱 캐시를 읽지 않은 것입니다.
 */
data class AppAccessSnapshot(
    val identity: BrowserIdentity?,
    val session: LoginSession?,
    val memberEpoch: String?,
    val app: AccessCacheEntry?,
)

/**
 * 앱 요청 판정(Envoy ext_authz)이 Redis를 네 번(브라우저 세션, 로그인 세션, 회원 세대, 앱 캐시) 오가던 것을 Lua 한 번으로 묶습니다(S15P31A406-598).
 *
 * - 값을 읽기만 하고 해석·판정은 [BrowserSessionRepository.parse], [RedisSessionRepository.parse]·[RedisSessionRepository.isCurrent],
 *   [kr.co.gscode.auth.accesscache.service.AccessCacheService.app]이 따로 읽을 때와 같은 코드로 합니다. 결과·TTL·갱신 규칙은 바뀌지 않습니다.
 * - 앱 캐시의 사용 기록(주기 갱신 대상)은 예전처럼 로그인 세션이 확인된 요청만 남기도록, 세션 구조와 세대가 맞을 때만 앱 캐시를 읽습니다.
 * - 로그인 세션·회원 세대 키는 브라우저 세션 값에서 만들므로 Lua에 미리 넘기지 못합니다. 플랫폼 Redis는 단일 인스턴스(클러스터 아님)라
 *   이렇게 읽어도 됩니다. Redis Cluster로 옮기면 키를 한 슬롯에 모으거나 두 번에 나눠 읽어야 합니다.
 */
@Repository
class AppAccessSnapshotRepository(
    private val redis: StringRedisTemplate,
    private val browsers: BrowserSessionRepository,
    private val cacheStore: RedisAccessCacheStore,
    private val properties: AccessCacheProperties,
    private val clock: Clock,
) {
    private val script =
        DefaultRedisScript(
            """
            local out = {'', '', '', '', '', '', '', ''}
            local browser = redis.call('GET', KEYS[1])
            if not browser then return out end
            out[1] = browser
            local sessionId, memberId, expiresAt, host = string.match(browser, '^([^\n]+)\n([^\n]+)\n([^\n]+)\n([^\n]+)$')
            if not sessionId or host ~= ARGV[1] then return out end
            local session = redis.call('HMGET', ARGV[5] .. sessionId, 'memberId', 'expiresAt', 'version', 'epoch')
            for i = 1, 4 do out[i + 1] = session[i] or '' end
            if session[1] ~= memberId or not session[4] or session[4] == '' then return out end
            local epoch = redis.call('GET', ARGV[6] .. memberId .. ARGV[7])
            if not epoch then return out end
            out[6] = epoch
            if epoch ~= session[4] or ARGV[4] ~= '1' then return out end
            """.trimIndent() + "\n" +
                RedisAccessCacheStore.readLua("KEYS[2]", "KEYS[3]", "KEYS[4]", "ARGV[2]", "ARGV[3]", "true") + "\n" +
                """
                out[7] = generation
                if fields[1] == generation and fields[2] then out[8] = fields[2] end
                return out
                """.trimIndent(),
            List::class.java,
        )

    /** 쿠키 형식이 틀리면 Redis를 읽지 않고 null입니다([BrowserSessionRepository.find]와 같음). */
    fun read(
        token: String?,
        host: String,
        domain: String,
    ): AppAccessSnapshot? {
        if (token == null || !BrowserSessionRepository.SECRET.matches(token)) return null
        val kind = AccessCacheKind.APPS
        val values =
            redis
                .execute(
                    script,
                    listOf(browsers.key(token), cacheStore.generationKey(kind), cacheStore.dataKey(kind, domain), cacheStore.hotKey(kind)),
                    host,
                    domain,
                    clock.millis().toString(),
                    if (properties.enabled) "1" else "0",
                    RedisSessionRepository.SESSION_PREFIX,
                    RedisSessionRepository.MEMBER_EPOCH_PREFIX,
                    RedisSessionRepository.MEMBER_EPOCH_SUFFIX,
                ).map { it.toString() }
        check(values.size == 8)
        val identity = browsers.parse(values[0].ifEmpty { null }, host)
        val session =
            identity?.let { found ->
                RedisSessionRepository.parse(
                    found.sessionId,
                    listOf("memberId", "expiresAt", "version", "epoch")
                        .zip(values.subList(1, 5))
                        .filter { it.second.isNotEmpty() }
                        .toMap(),
                )
            }
        return AppAccessSnapshot(
            identity,
            session,
            values[5].ifEmpty { null },
            values[6].takeIf { it.isNotEmpty() }?.let { AccessCacheEntry(it, values[7].ifEmpty { null }) },
        )
    }
}
