package kr.co.gscode.auth.accesscache.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import java.time.Duration

/**
 * 앱 정보는 Redis에 [timeToLive]만큼 캐시합니다. 회원(역할·활성 여부·부서)은 Redis가 아니라 인증 서버 pod 메모리에
 * [memberTimeToLive]만큼만 두고, 0이면 캐시하지 않고 판정마다 DB에서 읽습니다(ADR 0059, S15P31A406-598).
 * [memberMaxEntries]는 pod 하나가 메모리에 두는 회원 수의 상한입니다.
 */
@ConfigurationProperties("auth.access-cache")
data class AccessCacheProperties(
    val enabled: Boolean = true,
    val maintenanceEnabled: Boolean = true,
    val timeToLive: Duration = Duration.ofSeconds(30),
    val negativeTimeToLive: Duration = Duration.ofSeconds(5),
    val refreshInterval: Duration = Duration.ofSeconds(10),
    val memberTimeToLive: Duration = Duration.ofSeconds(1),
    val memberMaxEntries: Int = 10_000,
) {
    init {
        require(timeToLive.toMillis() in 1000..60_000)
        require(negativeTimeToLive.toMillis() in 100..timeToLive.toMillis())
        require(refreshInterval.toMillis() in 1000..timeToLive.toMillis())
        // 권한 회수가 늦게 반영되는 최악의 시간이므로 2초를 넘기지 않습니다.
        require(!memberTimeToLive.isNegative && memberTimeToLive.toMillis() <= 2000)
        require(memberMaxEntries in 1..100_000)
    }
}

@Configuration
@EnableScheduling
@EnableConfigurationProperties(AccessCacheProperties::class)
class AccessCacheConfiguration
