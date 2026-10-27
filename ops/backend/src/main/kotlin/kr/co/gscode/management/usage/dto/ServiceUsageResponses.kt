package kr.co.gscode.management.usage.dto

import kr.co.gscode.management.health.domain.AppEnv
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 활용도(OPS-05).
 *
 * @property range 조회 범위(`7d`·`30d`·`90d`)
 * @property env 고른 환경. 생략했으면 null(DEV·PROD 합산)
 * @property lastAccessedAt 마지막 접속 시각(기간과 무관). 접속 기록이 없으면, 환경을 생략했을 때만 앱의 마지막 접속 시각
 * @property totalUsers 기간 안의 서로 다른 사용자 수. 일별 `userCount`의 합이 아님
 * @property days 기간의 모든 날. 오래된 순이고, 접속이 없는 날은 0
 */
data class ServiceUsageResponse(
    val range: String,
    val env: AppEnv?,
    val lastAccessedAt: OffsetDateTime?,
    val totalUsers: Long,
    val days: List<UsageDayResponse>,
)

/** 하루의 사용자 수입니다. */
data class UsageDayResponse(
    val date: LocalDate,
    val userCount: Long,
)
