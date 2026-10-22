package kr.co.gscode.auth.accesscache.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import java.time.Duration

@ConfigurationProperties("auth.access-cache")
data class AccessCacheProperties(
    val enabled: Boolean = true,
    val maintenanceEnabled: Boolean = true,
    val timeToLive: Duration = Duration.ofSeconds(30),
    val negativeTimeToLive: Duration = Duration.ofSeconds(5),
    val refreshInterval: Duration = Duration.ofSeconds(10),
) {
    init {
        require(timeToLive.toMillis() in 1000..60_000)
        require(negativeTimeToLive.toMillis() in 100..timeToLive.toMillis())
        require(refreshInterval.toMillis() in 1000..timeToLive.toMillis())
    }
}

@Configuration
@EnableScheduling
@EnableConfigurationProperties(AccessCacheProperties::class)
class AccessCacheConfiguration
