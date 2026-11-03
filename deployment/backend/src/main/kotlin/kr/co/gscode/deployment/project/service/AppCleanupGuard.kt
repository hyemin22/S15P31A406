package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/**
 * 운영 관리가 정리하는 앱에는 개발 배포(DEP-01), 공개 배포 요청(DEP-02), 공개 승인(APR-03)을 받지 않습니다(운영 관리 기능 명세 9.4.4, 미결 11).
 * 정리 중인 앱은 운영 관리 정리 작업이 진행 중(공유 DB 함수 `ops_app_current_operation`, 인증 서버와 같은 기준)이거나, 정리 2단계 전에 보관된(`ARCHIVED`) 앱입니다.
 * 작업 중에 새 개발 배포가 들어오면 pod가 다시 뜨거나 지우는 DB를 다시 쓰고, 승인은 작업 중인 앱을 운영 중으로 바꾸기 때문입니다.
 * 작업 전에 시작한 빌드가 작업 중에 끝나도 Jenkins 웹훅(HOOK-01)이 같은 판정으로 이미지를 반영하지 않습니다.
 *
 * 중지(`STOPPED`)를 마친 앱은 정리 중으로 보지 않습니다(S15P31A406-399). 담당자가 고쳐 확인용 배포를 하면 확인용 주소만 다시 뜨고,
 * 공개 요청이 승인되면 새 버전으로 다시 운영합니다. 폐기(`DISPOSED`)된 앱은 호출하는 쪽이 없는 앱(ERR-PROJ-01)으로 거절합니다.
 *
 * 호출하는 쪽이 앱 행을 잠근 트랜잭션 안에서 불러야 합니다. 운영 관리도 작업을 시작할 때 같은 앱 행을 잠그므로 둘 중 하나만 먼저 반영됩니다.
 */
@Component
class AppCleanupGuard(
    private val jdbcTemplate: JdbcTemplate,
) {
    /** @throws BusinessException 정리 중인 앱이거나 폐기된 앱이면 409 ERR-SVC-01 */
    fun requireNotInCleanup(app: App) {
        if (app.isDisposed || isInCleanup(app)) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
    }

    /**
     * 운영 관리 정리 작업이 진행 중이면 거절합니다. 프로젝트 삭제·이관(PROJ-09·10)이 진행 중인 비활성화와 엇갈리면,
     * 사용자가 지운 앱에 비활성화 기록이 남아 백업으로 복구할 수 있는 앱처럼 보이기 때문입니다(S15P31A406-373).
     * 중지된 앱은 작업이 없으면 지울 수 있습니다.
     *
     * @throws BusinessException 진행 중인 정리 작업이 있으면 409 ERR-SVC-01
     */
    fun requireNoRunningOperation(app: App) {
        if (runningOperation(checkNotNull(app.id)) != null) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
    }

    /** 운영 관리 정리 작업이 진행 중이거나 보관된(`ARCHIVED`) 앱인지 봅니다. 중지를 마친(`STOPPED`) 앱은 아닙니다. */
    fun isInCleanup(app: App): Boolean = app.status in CLEANUP_STATUSES || runningOperation(checkNotNull(app.id)) != null

    /** 운영 관리의 중지 작업(관리자 OPS-06·담당자 INT-14·자동 중지)이 진행 중인지 봅니다(S15P31A406-240). */
    fun isStopping(app: App): Boolean = runningOperation(checkNotNull(app.id)) == STOP

    private fun runningOperation(appId: Long): String? =
        jdbcTemplate.queryForObject("SELECT ops_app_current_operation(?)", String::class.java, appId)

    private companion object {
        val CLEANUP_STATUSES = setOf(AppStatus.ARCHIVED)

        /** `ops_app_current_operation`이 돌려주는 중지 작업 이름 */
        const val STOP = "STOP"
    }
}
