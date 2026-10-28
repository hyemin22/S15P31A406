package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/**
 * 운영 관리가 정리하는 앱에는 개발 배포(DEP-01), 공개 배포 요청(DEP-02), 공개 승인(APR-03)을 받지 않습니다(운영 관리 기능 명세 9.4.4, 미결 11).
 * 중지된 앱에 새 개발 배포가 들어오면 pod가 다시 뜨고, 승인은 중지 중인 앱을 운영 중으로 바꾸기 때문입니다.
 * 중지 전에 시작한 빌드가 중지 뒤에 끝나도 Jenkins 웹훅(HOOK-01)이 같은 판정으로 이미지를 반영하지 않습니다.
 *
 * 정리 중인 앱은 상태가 `STOPPED`·`ARCHIVED`이거나, 운영 관리 정리 작업이 진행 중(공유 DB 함수 `ops_app_current_operation`, 인증 서버와 같은 기준)인 앱입니다.
 * 호출하는 쪽이 앱 행을 잠근 트랜잭션 안에서 불러야 합니다. 운영 관리도 작업을 시작할 때 같은 앱 행을 잠그므로 둘 중 하나만 먼저 반영됩니다.
 */
@Component
class AppCleanupGuard(
    private val jdbcTemplate: JdbcTemplate,
) {
    /** @throws BusinessException 정리 중인 앱이면 409 ERR-SVC-01 */
    fun requireNotInCleanup(app: App) {
        if (isInCleanup(app)) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
    }

    /** 운영 관리가 중지했거나(`STOPPED`·`ARCHIVED`) 정리 작업이 진행 중인 앱인지 봅니다. */
    fun isInCleanup(app: App): Boolean = app.status in CLEANUP_STATUSES || runningOperation(checkNotNull(app.id)) != null

    private fun runningOperation(appId: Long): String? =
        jdbcTemplate.queryForObject("SELECT ops_app_current_operation(?)", String::class.java, appId)

    private companion object {
        val CLEANUP_STATUSES = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
    }
}
