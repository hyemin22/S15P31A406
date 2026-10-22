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
    }
}
