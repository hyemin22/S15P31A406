package kr.co.gscode.management.health.domain

/**
 * 헬스체크할 앱의 환경 하나입니다(기능 명세서 9.1.4).
 *
 * @property domain 앱 도메인. 검사 주소를 만듭니다.
 * @property operationInProgress 재시작·복구 작업 중인지입니다. 작업 중에는 장애·복구 알림을 보내지 않고 작업 결과 알림에 맡깁니다(9.1.5).
 */
data class HealthCheckTarget(
    val appId: Long,
    val env: AppEnv,
    val domain: String,
    val operationInProgress: Boolean = false,
)
