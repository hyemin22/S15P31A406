package kr.co.gscode.management.service.domain

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthState
import java.time.OffsetDateTime

/**
 * 앱 목록(OPS-01) 한 행의 앱 정보입니다. 파생 상태(비활성·심사 중·진행 중 작업)는 정리(B)의 `LifecycleStateService`에서 따로 채웁니다.
 *
 * @property environments 배포가 있는 환경. PROD, DEV 순서입니다.
 * @property appHealth 앱 단위 헬스(DB 함수 `ops_app_health`)
 * @property healthChecked 지금 헬스체크 대상인지(DB 함수 `ops_app_health_checked`)
 * @property usesAppDatabase 앱 데이터를 저장하는 앱인지. 지난 `FE_BE_DB`이거나 앱 전용 DB·테이블 데이터 소스가 있는 `FE_BE`(S15P31A406-476)
 */
data class ServiceRow(
    val appId: Long,
    val name: String,
    val type: AppType,
    val status: AppStatus,
    val environments: List<AppEnv>,
    val lastAccessedAt: OffsetDateTime?,
    val owner: Owner,
    val appHealth: HealthState,
    val healthChecked: Boolean,
    val usesAppDatabase: Boolean = false,
) {
    /** 담당 현업자입니다. [retired]는 퇴사자(`member.status = INACTIVE`)인지입니다. */
    data class Owner(
        val memberId: Long,
        val name: String,
        val retired: Boolean,
        val employeeNo: String? = null,
        val department: String? = null,
    )
}

/**
 * 운영 현황 요약(OPS-09)의 장애 카드 숫자입니다. 가동·비활성 앱(`DEVELOPING`·`OPERATING`) 중에서 셉니다.
 *
 * @property unhealthy 앱 단위 헬스가 장애인 앱 수
 * @property unknown 앱 단위 헬스가 확인 불가인 앱 수
 */
data class HealthCounts(
    val unhealthy: Int,
    val unknown: Int,
)
