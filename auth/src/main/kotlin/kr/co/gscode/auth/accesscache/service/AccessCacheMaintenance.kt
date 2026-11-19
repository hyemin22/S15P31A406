package kr.co.gscode.auth.accesscache.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.auth.accesscache.config.AccessCacheProperties
import org.postgresql.PGConnection
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.sql.Connection
import javax.sql.DataSource

@Component
@ConditionalOnProperty(name = ["auth.access-cache.maintenance-enabled"], havingValue = "true", matchIfMissing = true)
class AccessCacheMaintenance(
    private val cache: AccessCacheService,
    private val dataSource: DataSource,
    private val properties: AccessCacheProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private var connection: Connection? = null

    @Scheduled(fixedDelayString = "\${auth.access-cache.refresh-interval:10s}", initialDelayString = "10s")
    fun refresh() {
        if (properties.enabled) {
            try {
                cache.refreshHotEntries()
            } catch (_: RuntimeException) {
                log.warn("접근 권한 캐시 주기 갱신을 완료하지 못했습니다.")
            }
        }
    }

    @Scheduled(fixedDelayString = "1s", initialDelayString = "1s")
    @Synchronized
    fun receiveChanges() {
        // 앱 캐시를 꺼도 회원 메모리 캐시(ADR 0059)를 켰으면 members 알림을 받아 바로 지웁니다.
        if (!properties.enabled && properties.memberTimeToLive.isZero) return
        try {
            val current =
                connection ?: dataSource.connection.also {
                    connection = it
                    it.autoCommit = true
                    it.createStatement().use { statement -> statement.execute("LISTEN gscode_access_changed") }
                    // 연결이 끊긴 동안 놓친 알림을 보정합니다. LISTEN 커밋 후 무효화해야 합니다.
                    cache.invalidateApps()
                    cache.invalidateMembers()
                }
            val kinds =
                current
                    .unwrap(PGConnection::class.java)
                    .getNotifications(1)
                    .orEmpty()
                    .map { it.parameter }
                    .toSet()
            if ("apps" in kinds) cache.invalidateApps()
            if ("members" in kinds) cache.invalidateMembers()
        } catch (_: Exception) {
            log.warn("접근 권한 변경 알림 연결 실패. 재연결하며 TTL로 보정합니다.")
            close()
        }
    }

    @PreDestroy
    @Synchronized
    fun close() {
        val previous = connection
        connection = null
        if (previous != null) {
            try {
                previous.createStatement().use { it.execute("UNLISTEN gscode_access_changed") }
            } catch (_: Exception) {
                // 이미 끊긴 연결도 반환합니다.
            } finally {
                try {
                    previous.close()
                } catch (_: Exception) {
                }
            }
        }
    }
}
