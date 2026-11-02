package kr.co.gscode.management.service.domain

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.HealthState

/**
 * 앱 목록(OPS-01)의 필터입니다. 조건은 모두 AND로 묶고, null이면 그 조건을 쓰지 않습니다(기능 명세서 9.1.2).
 *
 * @property statuses 저장 상태. null이면 `DISPOSED`를 뺀 전부
 * @property reviewing true면 심사 중만, false면 심사 중 제외
 * @property inactive true면 비활성만, false면 비활성 제외(가동 카드)
 * @property health 앱 단위 헬스
 * @property keyword 앱 이름이나 담당자 이름·사번 부분 일치
 */
data class ServiceFilter(
    val statuses: Set<AppStatus>? = null,
    val types: Set<AppType>? = null,
    val reviewing: Boolean? = null,
    val inactive: Boolean? = null,
    val health: HealthState? = null,
    val ownerId: Long? = null,
    val keyword: String? = null,
    val sort: ServiceSort = ServiceSort.LAST_ACCESSED_AT,
)

/** 앱 목록의 정렬입니다. CPU·메모리 정렬은 없습니다(현재 페이지만 Prometheus에서 가져오므로). */
enum class ServiceSort(
    val param: String,
) {
    /** 마지막 접속이 오래된 순. 접속 기록이 없으면 맨 앞 */
    LAST_ACCESSED_AT("lastAccessedAt"),

    /** 이름순 */
    NAME("name"),
    ;

    companion object {
        /** 쿼리 값(`lastAccessedAt`·`name`)을 정렬로 바꿉니다. 모르는 값이면 null입니다. */
        fun fromParam(param: String): ServiceSort? = entries.firstOrNull { it.param == param }
    }
}
