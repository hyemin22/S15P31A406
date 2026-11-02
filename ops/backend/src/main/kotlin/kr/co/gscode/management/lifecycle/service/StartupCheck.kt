package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.health.domain.AppHealthStatus
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * 재시작·복구의 기동 확인(기능 명세서 9.1.4, 9.3.10, 9.3.12). 실행을 다시 켠 뒤 헬스를 기동 중으로 바꾸고, 헬스체크 결과로 기준 환경의 기동을 기다린다.
 * 기다리는 동안 배포 플랫폼에 기다려도 풀리지 않는 실패(마이그레이션 Job 실패, Argo CD 동기화 실패, 이미지 받기 실패, 반복 재시작)가 있는지 물어,
 * 있으면 기한을 기다리지 않고 바로 실패로 닫는다(S15P31A406-398).
 * 헬스체크하지 않는 앱(정적 앱, `FE_ONLY`)과 배포가 없는 앱은 기동을 확인하지 않는다.
 */
@Component
class StartupCheck(
    private val appHealthService: AppHealthService,
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 배포가 있는 환경의 헬스를 기동 중으로 바꾼다. 중지 전의 헬스 값이 남아 있으므로, 바꿔야 이후의 헬스체크 결과로 기동을 판단할 수 있다.
     * 작업이 시작된 뒤 이미 바뀐 환경(리더가 바뀌어 처음 단계부터 다시 실행할 때)은 그대로 둔다. 정상이 된 환경을 되돌리면 기한이 지난 경우 바로 실패하기 때문이다.
     *
     * @param app 다시 켠 앱
     * @param operation 진행 중인 재시작·복구
     */
    fun markStarting(
        app: AppRuntime,
        operation: RunningOperation,
    ) {
        if (!app.hasHealthCheck) return
        app.environments.forEach { appHealthService.markStarting(app.appId, it, unlessChangedSince = operation.startedAt) }
    }

    /**
     * 기준 환경(PROD, 없으면 DEV)이 정상이면 다음 단계로, 아직 기동 중이면 [CHECK_INTERVAL] 뒤 다시 확인한다.
     * 헬스가 장애로 바뀌거나 전달한 실행 재개 시각부터 [DEADLINE]이 지나면 [onTimeout]으로 되돌리고 실패로 닫는다.
     * 아직 기동 중일 때 배포가 있는 환경 중 하나라도 배포 플랫폼이 기동 실패를 알려 주면 그 원인으로 바로 [onTimeout]을 부른다.
     * 재시작 절차가 최초 EXECUTION_RESUMED 시각을 전달하므로 DB 복원 시간은 제외하고 리더 변경으로 기한이 늘어나지 않는다.
     *
     * @param app 기동을 기다리는 앱
     * @param operation 진행 중인 재시작·복구
     * @param onTimeout 기동 실패 설명을 받아 되돌리고 실패 결과를 돌려준다
     * @return 단계 결과
     */
    fun await(
        app: AppRuntime,
        operation: RunningOperation,
        onTimeout: (String) -> StepResult,
    ): StepResult {
        val env = app.baseEnv
        if (!app.hasHealthCheck || env == null) return StepResult.Next
        val health = appHealthService.healthOf(app.appId, env)
        if (health == AppHealthStatus.HEALTHY) return StepResult.Next
        startupFailure(app, operation)?.let { return onTimeout(it) }
        val expired = !OffsetDateTime.now(clock).isBefore(operation.startedAt.plus(DEADLINE))
        if (health == AppHealthStatus.UNHEALTHY || expired) {
            return onTimeout("기동 유예 5분 안에 ${env.name} 환경이 정상이 되지 않았습니다")
        }
        return StepResult.Retry("${env.name} 환경의 기동을 기다립니다", CHECK_INTERVAL)
    }

    /** 배포가 있는 환경에서 배포 플랫폼이 찾은 기동 실패 원인이다. 묻지 못하면 헬스체크로만 판단하도록 null이다. */
    private fun startupFailure(
        app: AppRuntime,
        operation: RunningOperation,
    ): String? =
        app.environments.firstNotNullOfOrNull { env ->
            try {
                deploymentRuntimeClient.startupFailure(app.appId, env, operation.startedAt)?.let { "${env.name} 환경의 기동이 실패했습니다: $it" }
            } catch (e: Exception) {
                log.warn("배포 플랫폼에 기동 실패를 묻지 못해 헬스체크로만 판단합니다. appId={}, env={}", app.appId, env, e)
                null
            }
        }

    private companion object {
        /** 기동 기한. 기동 유예 5분(9.1.4)에 헬스체크 한 주기(30초)를 더해, 유예가 끝난 뒤의 검사 결과까지 기다린다. */
        val DEADLINE: Duration = Duration.ofMinutes(5).plusSeconds(30)

        /** 기동을 다시 확인하는 간격. 헬스체크 주기(30초)의 절반이다. */
        val CHECK_INTERVAL: Duration = Duration.ofSeconds(15)
    }
}
