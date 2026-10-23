package kr.co.gscode.management.health.dto

import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthState
import java.time.OffsetDateTime

/**
 * OPS-02 헬스 조회 응답입니다.
 *
 * @property appHealth 앱 단위 헬스. PROD가 있으면 PROD, 없으면 DEV의 헬스이고, 배포가 없으면 `NOT_APPLICABLE`입니다(기능 명세서 0.4).
 * @property environments 배포가 있는 환경. PROD, DEV 순서입니다.
 */
data class ServiceHealthResponse(
    val projectId: Long,
    val type: AppType,
    val appHealth: HealthState,
    val environments: List<EnvironmentHealthResponse>,
)

/**
 * 환경 하나의 헬스입니다.
 *
 * @property consecutiveFailures 연속 실패 횟수
 * @property lastHealthyAt 마지막으로 정상이었던 시각
 * @property changedAt 헬스 상태가 바뀐 시각
 * @property startingUntil 기동 중일 때 기동 유예(5분)가 끝나는 시각. 그 밖에는 null
 */
data class EnvironmentHealthResponse(
    val env: AppEnv,
    val health: HealthState,
    val consecutiveFailures: Int,
    val lastCheckedAt: OffsetDateTime?,
    val lastHealthyAt: OffsetDateTime?,
    val changedAt: OffsetDateTime?,
    val startingUntil: OffsetDateTime?,
)
