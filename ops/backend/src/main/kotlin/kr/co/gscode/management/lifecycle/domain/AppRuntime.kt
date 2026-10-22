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

    /** 헬스체크하는 앱인가(기능 명세서 9.1.4). 백엔드가 있는 앱만 검사하고, 그 밖의 타입은 재시작·복구 때 기동 확인을 건너뛴다. */
    val hasHealthCheck: Boolean
        get() = type == AppType.FE_BE || type == AppType.FE_BE_DB

    /** 앱 단위 헬스의 기준 환경(기능 명세서 0.4). PROD가 있으면 PROD, 없으면 DEV. 배포가 없으면 null이다. */
    val baseEnv: AppEnv?
        get() = if (AppEnv.PROD in environments) AppEnv.PROD else environments.firstOrNull()
}
