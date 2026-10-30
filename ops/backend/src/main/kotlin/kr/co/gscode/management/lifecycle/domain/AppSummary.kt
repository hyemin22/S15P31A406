package kr.co.gscode.management.lifecycle.domain

/**
 * 정리 화면(정리 현황 LC-01)에 보이는 앱 정보.
 *
 * @property runtime 타입과 배포된 환경
 */
data class AppSummary(
    val name: String,
    val runtime: AppRuntime,
    val owner: Owner,
) {
    /**
     * 담당 현업자.
     *
     * @property retired 퇴사자(`member.status = INACTIVE`)인가
     */
    data class Owner(
        val memberId: Long,
        val name: String,
        val retired: Boolean,
        val employeeNo: String? = null,
        val department: String? = null,
    )
}
