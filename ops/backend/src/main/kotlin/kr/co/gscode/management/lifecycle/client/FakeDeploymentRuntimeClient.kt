package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.global.fake.FakeImplementation
import kr.co.gscode.management.health.domain.AppEnv
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * 배포 플랫폼 내부 API(기능 명세서 미결 11)가 생기기 전까지 쓰는 가짜 클라이언트. 실제로는 아무것도 바꾸지 않고,
 * 요청한 서빙 상태를 메모리에 기억해 [servingOf]로 돌려준다. 실제 클라이언트를 만들면 지운다.
 */
@Component
@FakeImplementation("배포 플랫폼 런타임 제어 내부 API(기능 명세 미결 11)")
class FakeDeploymentRuntimeClient : DeploymentRuntimeClient {
    private val log = LoggerFactory.getLogger(javaClass)
    private val serving = ConcurrentHashMap<Pair<Long, AppEnv>, ServingMode>()

    override fun rejectReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
    ) {
        log.warn("[가짜 배포 플랫폼] 심사 반려를 요청했지만 실제로 반려하지 않습니다. projectId={}", projectId)
    }

    override fun switchServing(
        projectId: Long,
        env: AppEnv,
        mode: ServingMode,
    ) {
        serving[projectId to env] = mode
        log.warn("[가짜 배포 플랫폼] 서빙 전환을 기억만 합니다. projectId={}, env={}, mode={}", projectId, env, mode)
    }

    override fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
    ) {
        log.warn("[가짜 배포 플랫폼] 실행 정지·재개를 요청했지만 실제로 바꾸지 않습니다. projectId={}, env={}, running={}", projectId, env, running)
    }

    override fun deleteResources(
        projectId: Long,
        env: AppEnv,
    ) {
        log.warn("[가짜 배포 플랫폼] 자원 제거를 요청했지만 실제로 지우지 않습니다. projectId={}, env={}", projectId, env)
    }

    override fun redeploy(
        projectId: Long,
        env: AppEnv,
    ) {
        log.warn("[가짜 배포 플랫폼] 재배포를 요청했지만 실제로 만들지 않습니다. projectId={}, env={}", projectId, env)
    }

    override fun deleteDataVolume(projectId: Long) {
        log.warn("[가짜 배포 플랫폼] 데이터 볼륨 삭제를 요청했지만 실제로 지우지 않습니다. projectId={}", projectId)
    }

    override fun deleteConfig(projectId: Long) {
        log.warn("[가짜 배포 플랫폼] 앱 설정 삭제를 요청했지만 실제로 지우지 않습니다. projectId={}", projectId)
    }

    override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> =
        serving.filterKeys { it.first == projectId }.mapKeys { it.key.second }
}
