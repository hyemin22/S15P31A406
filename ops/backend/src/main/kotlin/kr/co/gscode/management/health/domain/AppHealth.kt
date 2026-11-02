package kr.co.gscode.management.health.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import kr.co.gscode.management.app.domain.App
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import java.io.Serializable
import java.time.Duration
import java.time.OffsetDateTime

/**
 * 앱·환경별 헬스 상태입니다. 헬스체크 배치가 30초마다 갱신하고, 여러 인스턴스가 같은 값을 봅니다(기능 명세서 0.7, 9.1.4).
 * 헬스체크하는 환경에만 행이 있고, `NOT_APPLICABLE`(배포 없음, `STOPPED` 이후, 정적 앱)은 저장하지 않고 계산합니다.
 *
 * @param startedAt 환경이 새로 생기거나 다시 켜진 시각. 기동 유예(5분)의 시작이 됩니다.
 */
@Entity
@Table(name = "app_health")
class AppHealth(
    @MapsId("appId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "app_id")
    val app: App,
    env: AppEnv,
    startedAt: OffsetDateTime,
) {
    @EmbeddedId
    var id: AppHealthId = AppHealthId(env = env)
        protected set

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var health: AppHealthStatus = AppHealthStatus.STARTING
        protected set

    /** 연속 실패 횟수입니다. 정상에서 3회면 장애입니다. */
    @Column(name = "consecutive_failures", nullable = false)
    var consecutiveFailures: Int = 0
        protected set

    /** 연속 성공 횟수입니다. 장애 중 2회면 정상입니다. */
    @Column(name = "consecutive_successes", nullable = false)
    var consecutiveSuccesses: Int = 0
        protected set

    /** 기동 유예(5분)의 시작 시각입니다. `STARTING`일 때만 있습니다. */
    @Column(name = "starting_since")
    var startingSince: OffsetDateTime? = startedAt
        protected set

    @Column(name = "last_checked_at")
    var lastCheckedAt: OffsetDateTime? = null
        protected set

    /** 마지막으로 정상이었던 시각입니다. 장애 알림에 넣습니다. */
    @Column(name = "last_healthy_at")
    var lastHealthyAt: OffsetDateTime? = null
        protected set

    /** 헬스 상태가 바뀐 시각입니다. 복구 알림의 장애 지속 시간을 계산합니다. */
    @Column(name = "changed_at", nullable = false)
    var changedAt: OffsetDateTime = startedAt
        protected set

    /** 현재 장애의 알림을 보냈는지입니다. 같은 장애에는 1회만 보냅니다. */
    @Column(name = "alert_sent", nullable = false)
    var alertSent: Boolean = false
        protected set

    val env: AppEnv
        get() = id.env

    /**
     * 헬스체크 결과 하나를 반영합니다(기능 명세서 9.1.4).
     *
     * - 기동 중: 실패로 장애가 되지 않고 첫 성공에 정상이 됩니다. 기동 유예(5분)가 지나도 성공이 없으면 장애입니다.
     * - 정상: 연속 실패 3회면 장애입니다.
     * - 장애: 연속 성공 2회면 정상입니다.
     *
     * @param success 검사가 성공했는지
     * @param at 검사한 시각
     * @param notify 알림을 보낼 수 있는지. 재시작 작업 중에는 false로, 장애 알림을 보낸 것으로 치지 않고 작업이 끝난 뒤 첫 검사에서 알립니다.
     * @return 보내야 할 알림. 같은 장애에는 장애 알림을 한 번만 돌려주고, 복구 알림은 장애 알림을 보낸 장애가 끝날 때만 돌려줍니다.
     */
    fun recordCheck(
        success: Boolean,
        at: OffsetDateTime,
        notify: Boolean = true,
    ): HealthAlert? {
        lastCheckedAt = at
        if (success) {
            consecutiveSuccesses++
            consecutiveFailures = 0
        } else {
            consecutiveFailures++
            consecutiveSuccesses = 0
        }
        val recovered =
            when (health) {
                AppHealthStatus.STARTING ->
                    when {
                        success -> becomeHealthy(at)
                        !at.isBefore((startingSince ?: changedAt).plus(STARTING_GRACE)) -> becomeUnhealthy(at)
                        else -> null
                    }
                AppHealthStatus.HEALTHY, AppHealthStatus.UNKNOWN ->
                    when {
                        success -> becomeHealthy(at)
                        consecutiveFailures >= FAILURES_TO_UNHEALTHY -> becomeUnhealthy(at)
                        else -> null
                    }
                AppHealthStatus.UNHEALTHY -> if (consecutiveSuccesses >= SUCCESSES_TO_HEALTHY) becomeHealthy(at) else null
            }
        if (!notify) return null
        // 장애 알림은 알릴 수 있을 때 한 번 보냅니다. 작업 중에 장애가 됐으면 작업이 끝난 뒤 첫 검사가 보냅니다.
        if (health == AppHealthStatus.UNHEALTHY && !alertSent) {
            alertSent = true
            return HealthAlert.Unhealthy(lastHealthyAt)
        }
        return recovered
    }

    /** 기동 유예(5분)가 끝나는 시각입니다. 기동 중일 때만 있습니다(API 명세서 OPS-02 `startingUntil`). */
    val startingUntil: OffsetDateTime?
        get() = if (health == AppHealthStatus.STARTING) (startingSince ?: changedAt).plus(STARTING_GRACE) else null

    /**
     * 재시작으로 다시 켜진 환경을 기동 중으로 되돌립니다(기능 명세서 9.1.4). 연속 횟수와 알림 여부를 지우고 기동 유예를 새로 시작합니다.
     *
     * @param at 다시 켠 시각. 기동 유예(5분)의 시작이 됩니다.
     */
    fun markStarting(at: OffsetDateTime) {
        changeTo(AppHealthStatus.STARTING, at)
        startingSince = at
        consecutiveFailures = 0
        consecutiveSuccesses = 0
        alertSent = false
    }

    private fun becomeHealthy(at: OffsetDateTime): HealthAlert? {
        lastHealthyAt = at
        if (health == AppHealthStatus.HEALTHY) return null
        val unhealthySince = changedAt.takeIf { health == AppHealthStatus.UNHEALTHY }
        val alerted = alertSent
        changeTo(AppHealthStatus.HEALTHY, at)
        alertSent = false
        return if (unhealthySince != null && alerted) HealthAlert.Recovered(unhealthySince) else null
    }

    /** 장애로 바꿉니다. 장애 알림은 [recordCheck]가 알릴 수 있을 때 돌려줍니다. */
    private fun becomeUnhealthy(at: OffsetDateTime): HealthAlert? {
        changeTo(AppHealthStatus.UNHEALTHY, at)
        return null
    }

    private fun changeTo(
        next: AppHealthStatus,
        at: OffsetDateTime,
    ) {
        health = next
        changedAt = at
        startingSince = null
    }

    private companion object {
        const val FAILURES_TO_UNHEALTHY = 3
        const val SUCCESSES_TO_HEALTHY = 2
        val STARTING_GRACE: Duration = Duration.ofMinutes(5)
    }
}

/** 헬스 상태가 바뀌어 보내야 하는 알림입니다(기능 명세서 9.1.5). */
sealed interface HealthAlert {
    /**
     * 장애 알림입니다.
     *
     * @property lastHealthyAt 마지막으로 정상이었던 시각. 한 번도 정상이 아니었으면 null입니다.
     */
    data class Unhealthy(
        val lastHealthyAt: OffsetDateTime?,
    ) : HealthAlert

    /**
     * 복구 알림입니다.
     *
     * @property unhealthySince 장애가 시작된 시각. 지속 시간을 계산합니다.
     */
    data class Recovered(
        val unhealthySince: OffsetDateTime,
    ) : HealthAlert
}

/** `app_health`의 복합 키(앱·환경)입니다. 키 비교에 `equals`·`hashCode`가 필요해 `data class`로 둡니다. */
@Embeddable
data class AppHealthId(
    @Column(name = "app_id")
    var appId: Long = 0,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "env")
    var env: AppEnv = AppEnv.PROD,
) : Serializable

/** 배포 환경입니다. DB 타입 `app_env`와 값이 같아야 합니다. */
enum class AppEnv { DEV, PROD }

/** 저장하는 헬스 상태입니다. DB 타입 `app_health_status`와 값이 같아야 합니다. API의 `NOT_APPLICABLE`은 저장하지 않습니다. */
enum class AppHealthStatus { STARTING, HEALTHY, UNHEALTHY, UNKNOWN }
