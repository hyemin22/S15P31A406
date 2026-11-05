package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.global.fake.FakeImplementation
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.service.client.CONFIGURED
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/**
 * 배포 플랫폼 주소나 내부 호출 토큰을 설정하지 않았을 때(로컬) 쓰는 가짜 클라이언트. 실제로는 아무것도 바꾸지 않는다.
 * 설정하면 [HttpDeploymentRuntimeClient]를 쓴다.
 */
@Component
@ConditionalOnExpression("!($CONFIGURED)")
@FakeImplementation("배포 플랫폼 런타임 제어 내부 API(DEPLOYMENT_BASE_URL·OPS_DEPLOYMENT_INTERNAL_TOKEN 미설정)")
class FakeDeploymentRuntimeClient : DeploymentRuntimeClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun precheckStop(
        projectId: Long,
        operationId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 중단 사전 점검을 하지 않습니다. projectId={}", projectId)
    }

    override fun quiesceApp(
        projectId: Long,
        operationId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 실행 정지 반영을 확인하지 않습니다. projectId={}", projectId)
    }

    override fun deleteAppDatabases(
        projectId: Long,
        backupKey: String?,
        operationId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 앱 DB를 삭제하지 않습니다. projectId={}", projectId)
    }

    override fun restoreAppDatabases(
        projectId: Long,
        backupKey: String,
        operationId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 앱 DB를 복원하지 않습니다. projectId={}", projectId)
    }

    override fun purgeApp(
        projectId: Long,
        operationId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 앱 리소스를 최종 삭제하지 않습니다. projectId={}", projectId)
    }

    override fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
    ) {
        log.warn("[가짜 배포 플랫폼] 심사 취소를 요청했지만 실제로 취소하지 않습니다. projectId={}", projectId)
    }

    override fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
    ) {
        log.warn("[가짜 배포 플랫폼] 실행 정지·재개를 요청했지만 실제로 바꾸지 않습니다. projectId={}, env={}, running={}", projectId, env, running)
    }

    override fun checkRestart(projectId: Long): List<RestartBlocker> {
        log.warn("[가짜 배포 플랫폼] 재시작 전 점검을 요청했지만 실제로 점검하지 않습니다. projectId={}", projectId)
        return emptyList()
    }

    override fun revertDevRelease(projectId: Long): DevReleaseRevert {
        log.warn("[가짜 배포 플랫폼] 실패한 release 정리를 요청했지만 실제로 되돌리지 않습니다. projectId={}", projectId)
        return DevReleaseRevert.Refused("ERR-DEP-15", "확인용 주소가 이미 마지막으로 정상 기동한 release를 가리킵니다. 정리할 실패한 release가 없습니다.")
    }

    override fun startupFailure(
        projectId: Long,
        env: AppEnv,
        since: OffsetDateTime,
    ): String? = null

    override fun deleteResources(projectId: Long) {
        log.warn("[가짜 배포 플랫폼] 자원 제거를 요청했지만 실제로 지우지 않습니다. projectId={}", projectId)
    }

    override fun deleteDataVolume(projectId: Long) {
        log.warn("[가짜 배포 플랫폼] 데이터 볼륨 삭제를 요청했지만 실제로 지우지 않습니다. projectId={}", projectId)
    }

    override fun deleteConfig(projectId: Long) {
        log.warn("[가짜 배포 플랫폼] 앱 설정 삭제를 요청했지만 실제로 지우지 않습니다. projectId={}", projectId)
    }
}
