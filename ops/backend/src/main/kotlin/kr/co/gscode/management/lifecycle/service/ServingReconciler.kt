package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.TimeUnit

/**
 * 서빙 정합화(기능 명세서 0.7). 리더가 되면 `STOPPED`·`ARCHIVED`이고 진행 중 작업이 없는데 서빙 중인 환경을 중지 안내 화면으로 되돌린다.
 * 중지 뒤 배포 플랫폼 쪽에서 서빙이 되살아난 경우(재배포, 수동 조작)를 바로잡는다. 남은 작업을 이어서 진행하는 정합화는 [OperationExecutor]가 한다.
 *
 * 대상 목록을 읽은 뒤 되돌리기 전까지 재시작·복구가 시작될 수 있다. 그래서 앱마다 앱 행을 잠그고 상태와 진행 중 작업을 다시 확인한 뒤 되돌리고,
 * 배포 플랫폼 호출이 끝날 때까지 잠금을 유지해 그사이 작업이 시작되지 않게 한다.
 */
@Component
class ServingReconciler(
    private val leaderElection: LeaderElection,
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val transactionTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile
    private var wasLeader = false

    /** 리더가 아니었다가 리더가 된 때에만 정합화한다. 조회가 실패하면 다음 확인 때 다시 한다. */
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
    fun check() {
        val leader = leaderElection.isLeader()
        if (leader && !wasLeader) reconcile()
        wasLeader = leader
    }

    private fun reconcile() {
        for (appId in appRuntimeRepository.findStoppedAppIds()) {
            try {
                transactionTemplate.executeWithoutResult { reconcile(appId) }
            } catch (e: Exception) {
                log.error("서빙 정합화에 실패했습니다. appId={}", appId, e)
            }
        }
    }

    /** 앱 행을 잠그고, 아직 중지·보관 상태이고 진행 중 작업이 없을 때만 서빙 중인 환경을 중지 안내 화면으로 되돌린다. */
    private fun reconcile(appId: Long) {
        val status = lifecycleStateRepository.lockApp(appId) ?: return
        if (status != AppStatus.STOPPED && status != AppStatus.ARCHIVED) return
        if (lifecycleStateRepository.findRunningOperation(appId) != null) return
        deploymentRuntimeClient
            .servingOf(appId)
            .filterValues { it == ServingMode.NORMAL }
            .keys
            .forEach { env ->
                log.warn("중지된 앱이 서빙 중이라 중지 안내 화면으로 되돌립니다. appId={}, env={}", appId, env)
                deploymentRuntimeClient.switchServing(appId, env, ServingMode.STOPPED_NOTICE)
            }
    }
}
