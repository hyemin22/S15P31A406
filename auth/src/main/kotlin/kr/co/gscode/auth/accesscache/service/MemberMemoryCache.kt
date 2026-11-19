package kr.co.gscode.auth.accesscache.service

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.session.repository.Member
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 판정마다 읽던 `SELECT member`를 인증 서버 pod 메모리에 짧게 둡니다(ADR 0059, S15P31A406-598).
 *
 * - 값은 이 JVM 안에만 있으므로 Redis 값을 바꿔 권한을 얻는 경로(V4-EDGE-01, S15P31A406-548)는 다시 생기지 않습니다.
 * - 항목은 DB를 읽기 시작한 때부터 [AccessCacheProperties.memberTimeToLive]가 지나면 버립니다. 권한 회수는 길어야 이 시간만큼 늦습니다.
 * - `gscode_access_changed`의 members 알림·역할 변경·로그인 프로필 갱신이 [invalidateAll]·[invalidate]로 바로 지웁니다.
 *   지우는 동안 진행 중이던 DB 조회 결과는 세대가 바뀌었으므로 넣지 않습니다.
 * - 항목 수가 [AccessCacheProperties.memberMaxEntries]에 닿으면 만료된 항목을 치우고, 그래도 가득하면 새 항목을 넣지 않고 DB 값을 그대로 씁니다.
 */
@Component
class MemberMemoryCache internal constructor(
    private val properties: AccessCacheProperties,
    private val nanoTime: () -> Long,
) {
    @Autowired
    constructor(properties: AccessCacheProperties) : this(properties, System::nanoTime)

    private class Entry(
        val member: Member?,
        val expiresAt: Long,
    )

    private val entries = ConcurrentHashMap<Long, Entry>()
    private val generation = AtomicLong()
    private val ttl = properties.memberTimeToLive.toNanos()

    val size: Int get() = entries.size

    fun get(
        id: Long,
        load: (Long) -> Member?,
    ): Member? {
        if (ttl == 0L) return load(id)
        val startedAt = nanoTime()
        entries[id]?.takeIf { it.expiresAt - startedAt > 0 }?.let { return it.member }
        val observed = generation.get()
        val member = load(id)
        put(id, Entry(member, startedAt + ttl), observed, startedAt)
        return member
    }

    fun invalidate(id: Long) {
        generation.incrementAndGet()
        entries.remove(id)
    }

    fun invalidateAll() {
        generation.incrementAndGet()
        entries.clear()
    }

    private fun put(
        id: Long,
        entry: Entry,
        observed: Long,
        now: Long,
    ) {
        if (entries.size >= properties.memberMaxEntries && !entries.containsKey(id)) {
            entries.values.removeIf { it.expiresAt - now <= 0 }
            if (entries.size >= properties.memberMaxEntries) return
        }
        // 세대 비교를 compute 안에서 해 무효화와 겹친 조회가 지운 뒤의 자리에 이전 값을 넣지 못하게 합니다.
        entries.compute(id) { _, existing -> if (generation.get() == observed) entry else existing }
    }
}
