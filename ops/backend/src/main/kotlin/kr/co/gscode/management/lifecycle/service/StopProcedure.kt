package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * 중지 절차(기능 명세서 9.3.6). 자동 중지(수행자 없음)와 수동 중지(OPS-06)가 같은 절차를 쓴다.
 *
 * 서빙을 먼저 막아 사용자 요청과 쓰기를 멈춘 뒤 백업하고 실행을 멈춘다. 서빙을 막은 뒤 실패로 끝나면 서빙을 재개해 앱을 원래대로 둔다.
 * 실행 정지·권한 회수는 서빙이 이미 막혔고 백업도 있으므로, 실패하면 작업을 열어 둔 채 재시도한다.
 * 중지 알림(9단계)은 알림 발송 모듈이 생기면 붙인다.
 */
@Component
class StopProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appBackup: AppBackup,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val clock: Clock,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.STOP

    override val steps =
        listOf(
            OperationStep("REJECT_REVIEW", ::rejectReview),
            OperationStep("PRECHECK", ::precheck),
            OperationStep("STOP_SERVING", ::stopServing),
            OperationStep("BACKUP", ::backup),
            OperationStep("CONFIRM_TARGET", ::confirmTarget),
            OperationStep("STOP_EXECUTION", ::stopExecution),
            OperationStep("REVOKE_ACCESS", ::revokeAccess),
        )

    override fun complete(operation: RunningOperation): Completion {
        val backupKey =
            if (backupTarget(operation) == BackupTarget.NONE) {
                null
            } else {
                checkNotNull(appBackup.findBackup(operation)) { "백업 키가 없습니다. appId=${operation.appId}" }
            }
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.STOPPED)
        return Completion(backupKey = backupKey)
    }

    /** 심사 중(승인 대기)이면 반려를 요청한다. 보완 요청 뒤라 승인 대기가 없거나 이미 반려됐으면 건너뛴다. */
    private fun rejectReview(operation: RunningOperation): StepResult {
        if (!appRuntimeRepository.hasPendingReview(operation.appId)) return StepResult.Next
        val reason = listOfNotNull("앱 중지로 자동 반려", operation.reason).joinToString(": ")
        return call(operation, "배포 플랫폼에 심사 반려를 요청하지 못했습니다") {
            deploymentRuntimeClient.rejectReview(operation.appId, reason, operation.actorId)
        }
    }

    private fun precheck(operation: RunningOperation): StepResult {
        val target = backupTarget(operation)
        if (target == BackupTarget.NONE) return StepResult.Next
        return call(operation, "백업 사전 점검(대상 접속, S3 쓰기)에 실패했습니다") { appBackup.precheck(operation.appId, target) }
    }

    /** 배포가 있는 환경 모두를 중지 안내 화면으로 바꾼다. 일부만 바뀌고 실패하면 바뀐 환경도 되돌린다. */
    private fun stopServing(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        return call(operation, "배포 플랫폼에 서빙 전환을 요청하지 못했습니다", { resumeServing(app, it) }) {
            app.environments.forEach { deploymentRuntimeClient.switchServing(app.appId, it, ServingMode.STOPPED_NOTICE) }
        }
    }

    private fun backup(operation: RunningOperation): StepResult {
        val target = backupTarget(operation)
        if (target == BackupTarget.NONE) return StepResult.Next
        return call(operation, "백업하지 못했습니다", { resumeServing(runtime(operation), it) }) { appBackup.backup(operation, target) }
    }

    /**
     * 자동 중지만: 백업하는 사이 자동 중지 대상에서 빠졌는지 다시 확인한다.
     * 서빙을 막은 뒤라 이후로는 접속이 생기지 않고 연장은 진행 중 작업이라 막히므로, 이 뒤로는 대상이 바뀌지 않는다.
     */
    private fun confirmTarget(operation: RunningOperation): StepResult {
        if (operation.actorId != null) return StepResult.Next
        if (lifecycleStateService.find(operation.appId, LocalDate.now(clock))?.autoStopTarget == true) return StepResult.Next
        return resumeServing(runtime(operation), "자동 중지 대상이 아닙니다(접속·연장·심사 등)")
    }

    private fun stopExecution(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        if (!app.hasExecution) return StepResult.Next
        return call(operation, "배포 플랫폼에 실행 정지를 요청하지 못했습니다", { StepResult.Retry(it) }) {
            app.environments.forEach { deploymentRuntimeClient.setExecution(app.appId, it, running = false) }
        }
    }

    private fun revokeAccess(operation: RunningOperation): StepResult =
        call(operation, "데이터 권한을 회수하지 못했습니다", { StepResult.Retry(it) }) { appRuntimeRepository.revokeDataAccess(operation.appId) }

    /** 서빙을 재개하고 작업을 [detail]로 실패로 닫는다. 재개가 실패하면 로그를 남긴다(관리자가 실패 기록을 보고 조치). */
    private fun resumeServing(
        app: AppRuntime,
        detail: String,
    ): StepResult {
        for (env in app.environments) {
            try {
                deploymentRuntimeClient.switchServing(app.appId, env, ServingMode.NORMAL)
            } catch (e: Exception) {
                log.error("중지 실패 뒤 서빙 재개에 실패했습니다. appId={}, env={}", app.appId, env, e)
            }
        }
        return StepResult.Fail(detail)
    }

    private fun backupTarget(operation: RunningOperation): BackupTarget =
        checkNotNull(lifecycleStateService.find(operation.appId, LocalDate.now(clock))) { "앱이 없습니다. appId=${operation.appId}" }
            .backupTarget

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    /**
     * 외부 호출을 실행하고 성공하면 다음 단계로 간다. 예외가 나면 원인을 로그에만 남기고 [failure] 설명으로 [onFailure] 결과를 정한다.
     * 실패 기록의 설명은 화면(OPS-10)에 그대로 보이므로 예외 메시지(내부 주소, SQL 등)를 넣지 않는다.
     */
    private inline fun call(
        operation: RunningOperation,
        failure: String,
        onFailure: (String) -> StepResult = { StepResult.Fail(it) },
        block: () -> Unit,
    ): StepResult =
        try {
            block()
            StepResult.Next
        } catch (e: Exception) {
            log.error("{}. appId={}", failure, operation.appId, e)
            onFailure(failure)
        }
}
