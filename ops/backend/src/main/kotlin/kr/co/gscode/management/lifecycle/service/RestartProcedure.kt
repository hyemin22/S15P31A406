package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.BackupTarget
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
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * 재시작 절차(기능 명세서 9.3.10). 중지된(`STOPPED`) 앱의 데이터 권한을 복구한 뒤 실행을 다시 켜고 기동을 확인한다.
 *
 * 앱 주소는 인증 서버가 `app.status`로 여닫으므로 서빙 재개 단계는 없다(미결 18). 작업하는 동안 사용자에게는 닫혀 있고, 헬스체크 토큰만
 * 통과해 기동을 확인한다. 성공해 상태를 바꾸면([complete]) 주소가 열린다.
 * 실행 재개·기동 확인이 실패하면 [rollback]으로 실행을 다시 멈추고, 다시 부여했을 수 있는 권한은 [failed]가 회수해 `STOPPED`인 앱을 원래대로 둔다.
 * 리더가 바뀌면 처음 단계부터 다시 실행하므로, 권한 재부여가 끝난 뒤에 기동 확인이 실패할 수도 있다. 그래서 어느 단계에서 실패했든 모두 되돌린다(모두 멱등).
 * 되돌리기는 실행을 멈추기 전에 [ExecutionProgress.markStopped]로 남긴다. 실행 정지가 일부 실패해 같은 단계를 다시 실행하거나 리더가 바뀌어
 * 처음 단계부터 다시 실행해도, 기록이 있으면 모든 단계가 원래 판정(헬스 확인, 실행 재개, DB 복원) 없이 되돌리기만 이어 간다(S15P31A406-531).
 * 권한 재부여는 실패하면 작업을 열어 둔 채 재시도한다.
 * 알림은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보낸다.
 */
@Component
class RestartProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val startupCheck: StartupCheck,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
    private val appBackup: AppBackup,
    private val progress: ExecutionProgress,
    private val appHealthService: kr.co.gscode.management.health.service.AppHealthService,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 되돌리기를 시작한 원인(시작 기록 ID별). 같은 리더에서 다시 시도할 때 실패 기록에 원래 원인을 남긴다. 리더가 바뀌면 없어 [ROLLBACK_RESUMED]를 쓴다. */
    private val rollbackCauses = ConcurrentHashMap<Long, String>()

    override val operation = Operation.RESTART

    override val steps =
        listOf(
            OperationStep("CHECK_PROMOTION", rollingBackOr(::checkPromotion)),
            OperationStep("RESTORE_DATA", rollingBackOr(::restoreData)),
            OperationStep("GRANT_ACCESS", rollingBackOr(::grantAccess)),
            OperationStep("RESUME_EXECUTION", rollingBackOr(::resumeExecution)),
            OperationStep("STARTUP_TIMEOUT", rollingBackOr(::awaitStartup, last = true)),
        )

    /**
     * 이 작업이 되돌리기에 들어섰으면 [step]을 실행하지 않는다. 앞 단계는 건너뛰고, 마지막 단계(기동 확인)에서 되돌리기를 이어 가
     * 실패 단계가 리더 교체와 관계없이 같게 남는다. 들어서지 않았으면 [step]을 실행한다.
     */
    private fun rollingBackOr(
        step: (RunningOperation) -> StepResult,
        last: Boolean = false,
    ): (RunningOperation) -> StepResult =
        { operation ->
            when {
                progress.findStopped(operation) == null -> step(operation)
                !last -> StepResult.Next
                else -> rollback(runtime(operation), rollbackCauses[operation.startedEventId] ?: ROLLBACK_RESUMED, operation)
            }
        }

    /** 운영 배포가 있으면 `OPERATING`, 없으면 `DEVELOPING`으로 돌리고 사용 기한을 지금부터 30일로 새로 잡는다. */
    override fun complete(operation: RunningOperation): Completion {
        val app = runtime(operation)
        val expiresAt = OffsetDateTime.now(clock).plusDays(EXPIRES_AFTER_DAYS)
        appRuntimeRepository.updateStatus(app.appId, if (AppEnv.PROD in app.environments) AppStatus.OPERATING else AppStatus.DEVELOPING)
        appRuntimeRepository.updateExpiresAt(app.appId, expiresAt)
        notifyRestarted(operation, expiresAt)
        return Completion(backupKey = appRuntimeRepository.findStoppedBackupKey(operation.appId))
    }

    /**
     * 실패 알림(9.3.10, 9.4.1): 재시작 실패는 담당자와 관리자가 플랫폼 알림으로 받는다.
     * 재시작한 관리자는 운영 관리 상세에서 실패를 보고, 담당자는 할 일이 없으므로 외부로 보내지 않는다(S15P31A406-444).
     */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        // 되돌리기 중 다시 부여했을 수 있는 권한을 회수한다. 실패 기록과 같은 트랜잭션이라, 실패하면 단계를 다시 실행하지 않고 기록만 다시 시도한다.
        appRuntimeRepository.revokeDataAccess(operation.appId)
        rollbackCauses.remove(operation.startedEventId)
        appHealthService.forget(operation.appId)
        val app = app(operation)
        notificationSender.record(
            NotificationMessage.forApp(
                NotificationMessage.title("재시작 실패", app.name),
                "앱을 다시 열지 못해 중단 상태로 남았습니다.\n원인: $detail (${FAILED_STEP_LABEL[failedStep] ?: failedStep})",
                operation.appId,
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
            NotificationMessage.forApp(
                NotificationMessage.title("재시작", app.name),
                "관리자가 앱을 다시 열었습니다. 지금부터 쓸 수 있습니다.\n사용 기한: ${expiresAt.atZoneSameInstant(clock.zone).toLocalDate()}",
                operation.appId,
            ),
            // 재시작한 관리자는 화면에서 결과를 보므로 담당자만 받는다(S15P31A406-444).
            NotificationRecipients(owners = listOf(app.owner)),
        )
    }

    /** 배포가 있는 환경 모두의 실행을 재개하고, 헬스체크하는 앱이면 헬스를 기동 중으로 바꾼다. 일부만 재개되고 실패하면 되돌린다. */
    private fun resumeExecution(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        if (!app.hasExecution) return StepResult.Next
        val result =
            log.callStep(operation, "배포 플랫폼에 실행 재개를 요청하지 못했습니다", { rollback(app, it, operation) }) {
                app.environments.forEach { deploymentRuntimeClient.setExecution(app.appId, it, running = true, operation.startedEventId) }
            }
        if (result != StepResult.Next) return result
        val started = progress.markStarted(operation)
        startupCheck.markStarting(app, operation.copy(startedAt = started))
        return StepResult.Next
    }

    /** 기준 환경이 정상이 될 때까지 기다린다([StartupCheck]). 기동하지 못하면 되돌린다. */
    private fun awaitStartup(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        val started = progress.findStarted(operation) ?: operation.startedAt
        return startupCheck.await(app, operation.copy(startedAt = started)) { rollback(app, it, operation) }
    }

    private fun grantAccess(operation: RunningOperation): StepResult =
        log.callStep(operation, "데이터 권한을 다시 부여하지 못했습니다", { StepResult.Retry(it) }) {
            appRuntimeRepository.grantDataAccess(operation.appId)
        }

    /**
     * 공개 승인한 앱 DB를 전환하는 중(`PROMOTING`)이면 DB 복원·실행 재개 전에 실패로 닫는다(S15P31A406-506).
     * 전환이 만드는 공개 DB를 재시작의 DB 복원이 중단 백업으로 덮어쓰지 않게 한다. 중단의 심사 취소 단계와 같은 계약이다.
     * 재시작 작업이 시작된 뒤에는 배포 플랫폼이 승인을 거절하므로 새 전환이 생기지 않고, 다시 실행해도 같다.
     */
    private fun checkPromotion(operation: RunningOperation): StepResult =
        if (appRuntimeRepository.findOpenReviewStatus(operation.appId) == PROMOTING) StepResult.Fail(PROMOTING_FAILURE) else StepResult.Next

    private fun restoreData(operation: RunningOperation): StepResult {
        val key = appRuntimeRepository.findStoppedBackupKey(operation.appId) ?: return StepResult.Next
        // 리더가 바뀌어 실행 재개 뒤에 다시 실행될 수 있다.
        return try {
            appBackup.restore(operation.appId, key, BackupTarget.APP_DB)
            StepResult.Next
        } catch (_: kr.co.gscode.management.lifecycle.client.DeploymentPendingException) {
            StepResult.Retry("다른 앱 작업이 끝나기를 기다립니다")
        } catch (e: Exception) {
            log.error("앱 DB를 복구하지 못했습니다. appId={}", operation.appId, e)
            failure(operation, "앱 DB를 복구하지 못했습니다")
        }
    }

    /** 이번 작업이 실행을 아직 재개하지 않았으면 그대로 실패로 닫고, 재개했으면 [rollback]한다. */
    private fun failure(
        operation: RunningOperation,
        detail: String,
    ): StepResult =
        if (progress.findStarted(operation) == null) {
            StepResult.Fail(detail)
        } else {
            rollback(runtime(operation), detail, operation)
        }

    /**
     * 중지 상태로 되돌리고 작업을 [detail]로 실패로 닫는다. 실행을 다시 멈춘다.
     * 배포 플랫폼 호출이 실패하면 로그를 남기고 나머지를 계속한다(관리자가 실패 기록을 보고 조치). 다시 부여했을 수 있는 권한은 [failed]가 회수한다.
     * 실행을 멈추기 전에 되돌리기에 들어섰음을 남겨, 이후 다시 실행되는 단계가 [rollingBackOr]로 되돌리기만 이어 가게 한다.
     */
    private fun rollback(
        app: AppRuntime,
        detail: String,
        operation: RunningOperation,
    ): StepResult {
        if (app.hasExecution) {
            progress.markStopped(operation)
            rollbackCauses.putIfAbsent(operation.startedEventId, detail)
            val running =
                app.environments.filter { env ->
                    try {
                        deploymentRuntimeClient.setExecution(app.appId, env, running = false, operation.startedEventId)
                        false
                    } catch (e: Exception) {
                        log.error("재시작 실패 뒤 실행을 다시 멈추지 못했습니다. appId={}, env={}", app.appId, env, e)
                        true
                    }
                }
            // 실행을 멈추지 못한 채 실패로 닫으면 중단 상태인데 pod가 계속 돌며 앱 DB를 쓴다. 작업을 열어 두고 같은 단계를 다시 실행해
            // 멈출 때까지 되돌리기를 다시 시도한다. 오래 이어지면 작업 지연 알림이 관리자에게 간다(9.3.10, S15P31A406-527).
            if (running.isNotEmpty()) return StepResult.Retry("$detail. ${running.joinToString()} 환경의 실행을 다시 멈추지 못해 다시 시도합니다")
        }
        return StepResult.Fail(detail)
    }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private companion object {
        /** 재시작 뒤 사용 기한(기능 명세서 9.3.10, 지금 + 30일) */
        const val EXPIRES_AFTER_DAYS = 30L

        const val PROMOTING = "PROMOTING"
        const val PROMOTING_FAILURE = "공개 승인한 앱 DB를 전환하는 중이라 재시작할 수 없습니다. 전환이 끝난 뒤 앱 상태를 확인하세요"

        /** 리더가 바뀌어 원래 원인을 모르는 채 되돌리기를 이어서 마쳤을 때의 실패 원인 */
        const val ROLLBACK_RESUMED = "재시작에 실패해 실행을 다시 멈추던 중이었습니다"

        val FAILED_STEP_LABEL =
            mapOf(
                "CHECK_PROMOTION" to "공개 승인 전환 확인",
                "RESTORE_DATA" to "앱 DB 복구",
                "RESUME_EXECUTION" to "실행 재개",
                "STARTUP_TIMEOUT" to "기동 확인",
                // 지난 기록의 실패 단계(서빙 재개 단계는 인증 서버가 맡으며 없앰)
                "RESUME_SERVING" to "서빙 재개",
            )
    }
}
