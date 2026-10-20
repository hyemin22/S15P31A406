package kr.co.gscode.management.lifecycle.domain

import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv

/**
 * 런타임 제어(서빙 전환, 실행 정지·재개)에 필요한 앱 정보.
 *
 * @property environments 배포 산출물이 있는 환경(기능 명세서 0.4). 비어 있으면 배포가 없는 앱이다
 */
data class AppRuntime(
    val appId: Long,
    val type: AppType,
    val environments: Set<AppEnv>,
) {
    /** 실행 컨테이너가 있는 앱인가. 정적 앱은 실행 정지·재개가 없다. */
    val hasExecution: Boolean
        get() = type != AppType.STATIC_WEBSITE
}
