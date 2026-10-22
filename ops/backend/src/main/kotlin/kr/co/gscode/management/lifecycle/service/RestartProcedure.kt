package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealthStatus
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * 재시작 절차(기능 명세서 9.3.10). 중지된(`STOPPED`) 앱의 실행을 다시 켜고, 기동을 확인한 뒤 서빙을 재개한다.
 *
 * 서빙은 기동을 확인할 때까지 중지 안내 화면으로 둔다. 실행 재개·기동 확인·서빙 재개가 실패하면 [rollback]으로 중지 상태(중지 안내 화면, 실행 정지,
 * 권한 회수)로 되돌려 `STOPPED`인 앱을 원래대로 둔다. 리더가 바뀌면 처음 단계부터 다시 실행하므로, 서빙 재개·권한 재부여가 끝난 뒤에 기동 확인이
 * 실패할 수도 있다. 그래서 되돌리기는 어느 단계에서 실패했든 모두 되돌린다(모두 멱등).
 * 권한 재부여는 앱이 이미 서빙 중이므로 실패하면 작업을 열어 둔 채 재시도한다.
 * 알림은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보낸다.
 */
@Component
class RestartProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appHealthService: AppHealthService,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.RESTART

    override val steps =
        listOf(
            OperationStep("RESUME_EXECUTION", ::resumeExecution),
            OperationStep("STARTUP_TIMEOUT", ::awaitStartup),
            OperationStep("RESUME_SERVING", ::resumeServing),
            OperationStep("GRANT_ACCESS", ::grantAccess),
        )

    /** 운영 배포가 있으면 `OPERATING`, 없으면 `DEVELOPING`으로 돌리고 사용 기한을 지금부터 30일로 새로 잡는다. */
    override fun complete(operation: RunningOperation): Completion {
        val app = runtime(operation)
        val expiresAt = OffsetDateTime.now(clock).plusDays(EXPIRES_AFTER_DAYS)
        appRuntimeRepository.updateStatus(app.appId, if (AppEnv.PROD in app.environments) AppStatus.OPERATING else AppStatus.DEVELOPING)
        appRuntimeRepository.updateExpiresAt(app.appId, expiresAt)
        notifyRestarted(operation, expiresAt)
        return Completion()
    }

    /** 실패 알림(9.3.10, 9.4.1): 재시작 실패는 담당자와 관리자가 받는다. */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        val app = app(operation)
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("재시작 실패", app.name),
                "실패 단계: ${FAILED_STEP_LABEL[failedStep] ?: failedStep}\n원인: $detail\n앱은 중지 상태로 남아 있습니다.",
                detailUrl(operation),
            ),
            NotificationRecipients(owners = listOf(app.owner), admins = true),
        )
    }

    private fun notifyRestarted(
        operation: RunningOperation,
        expiresAt: OffsetDateTime,
    ) {
        val app = app(operation)
        val actor = operation.actorId?.let { checkNotNull(entityManager.find(Member::class.java, it)) }
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("재시작", app.name),
                "관리자가 재시작했습니다.\n재시작한 관리자: ${actor?.name ?: "-"}\n사용 기한: ${expiresAt.atZoneSameInstant(clock.zone).toLocalDate()}",
                detailUrl(operation),
            ),
            NotificationRecipients(owners = listOf(app.owner), admins = true),
        )
    }

    /** 배포가 있는 환경 모두의 실행을 재개하고, 헬스체크하는 앱이면 헬스를 기동 중으로 바꾼다. 일부만 재개되고 실패하면 되돌린다. */
    private fun resumeExecution(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        if (!app.hasExecution) return StepResult.Next
        val result =
            log.callStep(operation, "배포 플랫폼에 실행 재개를 요청하지 못했습니다", { rollback(app, it) }) {
                app.environments.forEach { deploymentRuntimeClient.setExecution(app.appId, it, running = true) }
            }
        if (result != StepResult.Next || !app.hasHealthCheck) return result
        // 중지 전의 헬스 값이 남아 있으므로, 기동 중으로 바꿔야 이후의 헬스체크 결과로 기동을 판단할 수 있다.
        app.environments.forEach { appHealthService.markStarting(app.appId, it) }
        return StepResult.Next
    }

    /**
     * 기준 환경(PROD, 없으면 DEV)이 정상이 될 때까지 기다린다. 헬스가 장애로 바뀌거나 시작 기록부터 [STARTUP_DEADLINE]이 지나면 실패로 닫는다.
     * 기한을 시작 기록부터 세므로, 리더가 바뀌어 처음 단계부터 다시 실행해도 기한은 늘어나지 않는다.
     */
    private fun awaitStartup(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        val env = app.baseEnv
        if (!app.hasHealthCheck || env == null) return StepResult.Next
        val health = appHealthService.healthOf(app.appId, env)
        if (health == AppHealthStatus.HEALTHY) return StepResult.Next
        val expired = !OffsetDateTime.now(clock).isBefore(operation.startedAt.plus(STARTUP_DEADLINE))
        if (health == AppHealthStatus.UNHEALTHY || expired) {
            return rollback(app, "기동 유예 5분 안에 ${env.name} 환경이 정상이 되지 않았습니다")
        }
        return StepResult.Retry("${env.name} 환경의 기동을 기다립니다", STARTUP_CHECK_INTERVAL)
    }

    /** 배포가 있는 환경 모두의 서빙을 재개한다. 실패하면 되돌린다. */
    private fun resumeServing(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        return log.callStep(operation, "배포 플랫폼에 서빙 재개를 요청하지 못했습니다", { rollback(app, it) }) {
            app.environments.forEach { deploymentRuntimeClient.switchServing(app.appId, it, ServingMode.NORMAL) }
        }
    }

    private fun grantAccess(operation: RunningOperation): StepResult =
        log.callStep(operation, "데이터 권한을 다시 부여하지 못했습니다", { StepResult.Retry(it) }) {
            appRuntimeRepository.grantDataAccess(operation.appId)
        }

    /**
     * 중지 상태로 되돌리고 작업을 [detail]로 실패로 닫는다. 모든 환경을 중지 안내 화면으로 바꾸고, 실행을 멈추고, 다시 부여했을 수 있는 권한을 회수한다.
     * 배포 플랫폼 호출이 실패하면 로그를 남기고 나머지를 계속한다(관리자가 실패 기록을 보고 조치). 권한 회수는 DB 갱신이라 실패하면 예외로 재시도된다.
     */
    private fun rollback(
        app: AppRuntime,
        detail: String,
    ): StepResult {
        for (env in app.environments) {
            try {
                deploymentRuntimeClient.switchServing(app.appId, env, ServingMode.STOPPED_NOTICE)
            } catch (e: Exception) {
                log.error("재시작 실패 뒤 중지 안내 화면으로 되돌리지 못했습니다. appId={}, env={}", app.appId, env, e)
            }
        }
        if (app.hasExecution) {
            for (env in app.environments) {
                try {
                    deploymentRuntimeClient.setExecution(app.appId, env, running = false)
                } catch (e: Exception) {
                    log.error("재시작 실패 뒤 실행을 다시 멈추지 못했습니다. appId={}, env={}", app.appId, env, e)
                }
            }
        }
        appRuntimeRepository.revokeDataAccess(app.appId)
        return StepResult.Fail(detail)
    }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun detailUrl(operation: RunningOperation) = "/services/${operation.appId}"

    private companion object {
        /** 재시작 뒤 사용 기한(기능 명세서 9.3.10, 지금 + 30일) */
        const val EXPIRES_AFTER_DAYS = 30L

        /** 기동 기한. 기동 유예 5분(9.1.4)에 헬스체크 한 주기(30초)를 더해, 유예가 끝난 뒤의 검사 결과까지 기다린다. */
        val STARTUP_DEADLINE: Duration = Duration.ofMinutes(5).plusSeconds(30)

        /** 기동을 다시 확인하는 간격. 헬스체크 주기(30초)의 절반이다. */
        val STARTUP_CHECK_INTERVAL: Duration = Duration.ofSeconds(15)

        val FAILED_STEP_LABEL =
            mapOf(
                "RESUME_EXECUTION" to "실행 재개",
                "STARTUP_TIMEOUT" to "기동 확인",
                "RESUME_SERVING" to "서빙 재개",
            )
    }
}
