package kr.co.gscode.management.metrics.domain

import java.time.Duration

/**
 * 성능 지표(OPS-03)의 조회 범위입니다(기능 명세서 9.1.6). 점 간격은 1시간 1분, 24시간 5분, 7일 30분입니다.
 *
 * @property param 쿼리 파라미터 값
 */
enum class MetricsRange(
    val param: String,
    val duration: Duration,
    val step: Duration,
) {
    HOUR("1h", Duration.ofHours(1), Duration.ofMinutes(1)),
    DAY("24h", Duration.ofHours(24), Duration.ofMinutes(5)),
    WEEK("7d", Duration.ofDays(7), Duration.ofMinutes(30)),
    ;

    /** 점 하나의 값을 구하는 창(`rate`·`avg_over_time`)입니다. 점 간격이 짧아도 수집이 두 번 이상 들어가게 최소 2분으로 둡니다. */
    val window: Duration get() = maxOf(step, MIN_WINDOW)

    companion object {
        private val MIN_WINDOW: Duration = Duration.ofMinutes(2)

        /** 쿼리 파라미터 값으로 찾습니다. 없는 값이면 null입니다. */
        fun fromParam(value: String): MetricsRange? = entries.firstOrNull { it.param == value }
    }
}
