package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/**
 * 서빙 정합화(기능 명세서 0.7). 리더가 되면 `STOPPED`·`ARCHIVED`이고 진행 중 작업이 없는데 서빙 중인 환경을 중지 안내 화면으로 되돌린다.
 * 중지 뒤 배포 플랫폼 쪽에서 서빙이 되살아난 경우(재배포, 수동 조작)를 바로잡는다. 남은 작업을 이어서 진행하는 정합화는 [OperationExecutor]가 한다.
 */
@Component
class ServingReconciler(
    private val leaderElection: LeaderElection,
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appRuntimeRepository: AppRuntimeRepository,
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
                deploymentRuntimeClient
                    .servingOf(appId)
                    .filterValues { it == ServingMode.NORMAL }
                    .keys
                    .forEach { env ->
                        log.warn("중지된 앱이 서빙 중이라 중지 안내 화면으로 되돌립니다. appId={}, env={}", appId, env)
                        deploymentRuntimeClient.switchServing(appId, env, ServingMode.STOPPED_NOTICE)
                    }
            } catch (e: Exception) {
                log.error("서빙 정합화에 실패했습니다. appId={}", appId, e)
            }
        }
    }
}
