package kr.co.gscode.management.app.client

import kr.co.gscode.management.health.domain.AppEnv
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 알려 주는 앱 하나의 배포 정보입니다.
 *
 * @property lastDeployedAt 환경별 마지막 배포 시각. 배포가 없거나 배포 플랫폼이 모르는 환경은 빠집니다.
 * @property limits pod 하나의 CPU·메모리 상한(배포 설정 `resources.limit`). 없으면 null
 */
data class DeploymentInfo(
    val lastDeployedAt: Map<AppEnv, OffsetDateTime>,
    val limits: ResourceLimits?,
)

/** pod 하나의 CPU·메모리 상한입니다. */
data class ResourceLimits(
    val cpuMillicores: Int,
    val memoryMiB: Int,
)
