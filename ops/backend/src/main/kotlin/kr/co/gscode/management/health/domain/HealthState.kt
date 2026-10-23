package kr.co.gscode.management.health.domain

/**
 * API로 내보내는 헬스 값입니다(API 명세서 `Health`). 저장하는 [AppHealthStatus]에, 저장하지 않고 계산하는 `NOT_APPLICABLE`(해당 없음)을 더합니다.
 */
enum class HealthState {
    STARTING,
    HEALTHY,
    UNHEALTHY,
    UNKNOWN,
    NOT_APPLICABLE,
    ;

    companion object {
        /** 저장된 헬스 상태를 API 값으로 바꿉니다. */
        fun of(status: AppHealthStatus): HealthState = valueOf(status.name)

        /**
         * 배포가 있는 환경 하나의 헬스를 구합니다(기능 명세서 0.4·9.1.4).
         *
         * @param stored 저장된 헬스 행. 배포 직후 첫 검사 전이면 없습니다.
         * @param checked 앱이 지금 헬스체크 대상인지(`ops_app_health_checked`)
         * @return 대상이 아니면 `NOT_APPLICABLE`, 첫 검사 전이면 `STARTING`, 그 밖에는 저장된 헬스
         */
        fun of(
            stored: AppHealth?,
            checked: Boolean,
        ): HealthState =
            when {
                !checked -> NOT_APPLICABLE
                stored == null -> STARTING
                else -> of(stored.health)
            }
    }
}
