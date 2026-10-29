package kr.co.gscode.management.metrics.dto

import kr.co.gscode.management.health.domain.AppEnv
import java.time.OffsetDateTime

/**
 * 성능 지표(OPS-03).
 *
 * @property range 조회 범위(`1h`·`24h`·`7d`)
 * @property limits pod 하나의 CPU·메모리 상한(배포 플랫폼 내부 API). 배포 설정에 없거나 호출이 실패하면 null
 * @property points 앱 합계. 조회한 순간까지 점 간격마다 하나씩, 오래된 순이고 데이터가 없는 구간의 값은 null
 * @property pods pod별 값. pod 이름 순
 */
data class ServiceMetricsResponse(
    val env: AppEnv,
    val range: String,
    val limits: ResourceLimitsResponse?,
    val points: List<MetricsPointResponse>,
    val pods: List<PodMetricsResponse>,
)

/**
 * pod 하나의 성능 지표입니다.
 *
 * @property pod pod 이름. 지표에 pod 태그가 없는 앱이면 null
 * @property points 앱 합계와 같은 시각의 점
 */
data class PodMetricsResponse(
    val pod: String?,
    val points: List<MetricsPointResponse>,
)

/** pod 하나의 CPU·메모리 상한(배포 설정 `resources.limit`)입니다. */
data class ResourceLimitsResponse(
    val cpuMillicores: Int,
    val memoryMiB: Int,
)

/**
 * 한 시각의 성능 지표입니다. 앱 합계면 pod 값을 더한 값입니다.
 *
 * @property requestsPerSecond 초당 요청 수(TPS). `/actuator` 요청은 뺍니다.
 * @property avgResponseMs 평균 응답 시간(ms). 요청이 없으면 null
 * @property cpuMillicores CPU 사용량(millicore)
 * @property memoryMiB JVM 메모리 사용량(MiB)
 */
data class MetricsPointResponse(
    val at: OffsetDateTime,
    val requestsPerSecond: Double?,
    val avgResponseMs: Double?,
    val cpuMillicores: Int?,
    val memoryMiB: Int?,
)
