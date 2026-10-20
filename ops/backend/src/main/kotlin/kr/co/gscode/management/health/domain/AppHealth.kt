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
import java.time.OffsetDateTime

/**
 * 앱·환경별 헬스 상태입니다. 헬스체크 배치가 30초마다 갱신하고, 여러 인스턴스가 같은 값을 봅니다(기능 명세서 0.7, 9.1.4).
 * 헬스체크하는 환경에만 행이 있고, `NOT_APPLICABLE`(배포 없음, `STOPPED` 이후)은 저장하지 않고 계산합니다.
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
