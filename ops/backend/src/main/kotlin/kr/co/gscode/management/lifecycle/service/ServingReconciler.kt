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
 * 실패한 앱은 다음 확인 주기에 다시 처리하고, 성공하거나 더 이상 대상이 아닌 앱은 대기 목록에서 뺀다.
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

    /** 같은 리더가 유지되는 동안은 실패한 앱만 다시 확인한다. 리더를 잃으면 비우고 다음 선출 때 대상을 다시 조회한다. */
    private val pendingAppIds = linkedSetOf<Long>()

    /** 리더 선출 시 대상을 조회하고, 앱별 실패 또는 목록 조회 실패는 다음 10초 주기에 재시도한다. */
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
    fun check() {
        if (!leaderElection.isLeader()) {
            reset()
            return
        }
        if (!wasLeader) {
            try {
                pendingAppIds.addAll(appRuntimeRepository.findStoppedAppIds())
                wasLeader = true
            } catch (e: Exception) {
                log.error("서빙 정합화 대상을 조회하지 못했습니다. 다음 확인 때 다시 시도합니다.", e)
                return
            }
        }
        for (appId in pendingAppIds.toList()) {
            if (!leaderElection.isLeader()) {
                reset()
                return
            }
            try {
                transactionTemplate.executeWithoutResult { reconcile(appId) }
                pendingAppIds.remove(appId)
            } catch (e: Exception) {
                log.error("서빙 정합화에 실패했습니다. 다음 확인 때 다시 시도합니다. appId={}", appId, e)
            }
        }
    }

    private fun reset() {
        wasLeader = false
        pendingAppIds.clear()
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
