package kr.co.gscode.auth.accesscache.service

import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import kr.co.gscode.auth.accesscache.repository.AccessCacheEntry
import kr.co.gscode.auth.accesscache.repository.AccessCacheKind
import kr.co.gscode.auth.accesscache.repository.RedisAccessCacheStore
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppAccessRepository
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.repository.Member
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID

/**
 * 앱 정보를 Redis에 캐시합니다. 회원의 역할·활성 여부는 권한을 만드는 값이라 Redis 캐시에서 읽지 않고
 * [kr.co.gscode.auth.session.service.SessionService.activeMember]가 DB에서 읽어 pod 메모리([MemberMemoryCache])에만 짧게 둡니다
 * (S15P31A406-548, ADR 0059). 회원 무효화는 pod 메모리를 먼저 지우고, 배포 중 함께 도는 이전 버전 인증 서버를 위해 Redis 회원 캐시 세대도 바꿉니다.
 */
@Service
class AccessCacheService(
    private val store: RedisAccessCacheStore,
    private val apps: AppAccessRepository,
    private val members: AuthRepository,
    private val memberMemory: MemberMemoryCache,
    private val properties: AccessCacheProperties,
    transactions: PlatformTransactionManager,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reads =
        TransactionTemplate(transactions).apply {
            isReadOnly = true
            timeout = 3
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    fun app(domain: String): AppAccess? = app(domain, null)

    /**
     * [prefetched]는 판정 경로가 다른 Redis 값과 한 번에 읽어 온 앱 캐시 값입니다(S15P31A406-598).
     * 첫 읽기를 이 값으로 대신할 뿐, 미스·잠금·세대 규칙은 [app]과 같습니다.
     */
    fun app(
        domain: String,
        prefetched: AccessCacheEntry?,
    ): AppAccess? = lookup(AccessCacheKind.APPS, domain, AppAccess::class.java, false, prefetched) { apps.find(domain) }

    fun invalidateApps() = store.invalidate(AccessCacheKind.APPS)

    fun invalidateMembers() {
        memberMemory.invalidateAll()
        store.invalidate(AccessCacheKind.MEMBERS)
    }

    fun invalidateMember(id: Long) {
        memberMemory.invalidate(id)
        store.invalidateMember(id)
    }

    fun invalidateMembersAfterCommit() = invalidateAfterCommit { invalidateMembers() }

    fun invalidateMemberAfterCommit(id: Long) = invalidateAfterCommit { invalidateMember(id) }

    private fun invalidateAfterCommit(action: () -> Unit) {
        check(
            org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive(),
        )
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            object : org.springframework.transaction.support.TransactionSynchronization {
                override fun afterCommit() {
                    try {
                        action()
                    } catch (_: RuntimeException) {
                        // DB 커밋은 이미 끝났으므로 롤백 성공으로 오인시키지 않고 TTL 보정을 남깁니다.
                        log.error("회원 역할은 변경됐지만 접근 캐시 무효화에 실패했습니다. TTL 이내에 보정됩니다.")
                    }
                }
            },
        )
    }

    fun refreshHotEntries() {
        if (!store.beginRefreshCycle(properties.refreshInterval)) return
        for (kind in AccessCacheKind.entries) {
            for (key in store.hotKeys(kind, clock.millis())) {
                try {
                    when (kind) {
                        AccessCacheKind.APPS -> lookup(kind, key, AppAccess::class.java, true) { apps.find(key) }
                        AccessCacheKind.MEMBERS ->
                            key.toLongOrNull()?.let { id ->
                                lookup(kind, key, Member::class.java, true) { members.member(id) }
                            }
                    }
                } catch (_: RuntimeException) {
                    // 실패 시 TTL을 연장하지 않고 다음 요청이나 주기 갱신에서 다시 읽습니다.
                    log.warn("접근 권한 캐시 주기 갱신 실패 kind={}", kind)
                }
            }
        }
    }

    private fun <T : Any> lookup(
        kind: AccessCacheKind,
        key: String,
        type: Class<T>,
        refresh: Boolean,
        prefetched: AccessCacheEntry? = null,
        load: () -> T?,
    ): T? {
        if (!properties.enabled) return reads.execute { load() }
        val deadline = System.nanoTime() + 250_000_000
        var first = prefetched
        do {
            val entry = first ?: store.read(kind, key, clock.millis(), !refresh)
            first = null
            if (!refresh && entry.value != null) return decode(entry.value, type)
            val token = UUID.randomUUID().toString()
            if (store.lock(kind, key, token)) {
                try {
                    val current = store.read(kind, key, clock.millis(), !refresh)
                    if (!refresh && current.value != null) return decode(current.value, type)
                    // 트랜잭션은 미스/갱신에만 시작하고, DB 커밋이 끝난 뒤에 캐시에 넣습니다.
                    val value = reads.execute { load() }
                    val encoded = value?.let { json.writeValueAsString(it) } ?: MISSING
                    val ttl = if (value == null) properties.negativeTimeToLive else properties.timeToLive
                    if (store.write(kind, key, current.generation, token, encoded, ttl)) return value
                    // 조회 중 무효화되었으면 결과를 버리고 새 세대로 다시 조회합니다.
                } finally {
                    store.unlock(kind, key, token)
                }
            } else if (refresh) {
                return null
            }
            try {
                Thread.sleep(10)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DataAccessResourceFailureException("접근 권한 캐시 조회가 중단되었습니다.", interrupted)
            }
        } while (System.nanoTime() < deadline)
        throw DataAccessResourceFailureException("접근 권한 캐시를 갱신 중입니다. 다시 시도해 주세요.")
    }

    private fun <T : Any> decode(
        value: String,
        type: Class<T>,
    ): T? = if (value == MISSING) null else json.readValue(value, type)

    private companion object {
        const val MISSING = "__missing__"
    }
}
