package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRejectedException
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.LifecycleState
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
import java.time.LocalDate

/**
 * 중지 절차(기능 명세서 9.3.6). 자동 중지(수행자 없음)와 수동 중지(OPS-06)가 같은 절차를 쓴다.
 *
 * 인증 서버가 중지 시작 기록(`STOP_STARTED`)을 보고 앱 주소를 닫아 사용자 요청과 쓰기를 먼저 막으므로, 서빙 전환 단계는 없다(미결 18).
 * 그 뒤 실행 정지를 확인하고 쓰기를 차단한 뒤 앱 DB를 S3로 백업하고 DB·접속 권한을 회수한다(ADR 0039).
 * 실패로 끝나면 인증 서버가 실패 기록(`STOP_FAILED`)을 보고 주소를 다시 연다.
 * 실행 정지·권한 회수는 주소가 이미 닫혔으므로, 실패하면 작업을 열어 둔 채 재시도한다.
 * 실행 정지를 요청하기 직전에 진행 표식([ExecutionProgress.markStopped])을 남긴다. 리더가 바뀌어 처음 단계부터 다시 실행해도
 * 표식이 있으면 대상 재확인·심사 취소·사전 점검을 건너뛰므로, 이미 멈추거나 DB를 지운 앱을 실패로 닫아 주소를 다시 열지 않는다.
 * 그 뒤 단계는 모두 재시도로만 끝난다.
 * 알림(9단계)은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보내므로 기록이 롤백되면 알림도 남지 않는다.
 */
@Component
class StopProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
    private val appBackup: AppBackup,
    private val progress: ExecutionProgress,
    private val appHealthService: AppHealthService,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.STOP

    override val steps =
        listOf(
            OperationStep("CONFIRM_TARGET", ::confirmTarget),
            OperationStep("CANCEL_REVIEW", ::cancelReview),
            OperationStep("PRECHECK", ::precheck),
            OperationStep("STOP_EXECUTION", ::stopExecution),
            OperationStep("QUIESCE", ::quiesce),
            OperationStep("BACKUP", ::backup),
            OperationStep("DELETE_DATA", ::deleteData),
            OperationStep("REVOKE_ACCESS", ::revokeAccess),
        )

    override fun complete(operation: RunningOperation): Completion {
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.STOPPED)
        appHealthService.forget(operation.appId)
        notifyStopped(operation)
        return Completion(backupKey = appBackup.findBackup(operation))
    }

    override fun failureBackupKey(operation: RunningOperation): String? = appBackup.findBackup(operation)

    /**
     * 실패 알림(9.3.6): 관리자에게 실패 단계와 원인을 보낸다.
     * 같은 알림에 대한 자동 중지가 이번으로 3번 실패했으면 자동 재시도가 멈추므로 "수동 조치 필요"로 보낸다(9.3.7).
     * 외부 채널(Teams)에는 수동 조치가 필요할 때만 보낸다. 그 전 자동 중지 실패는 다음 날 다시 시도하고,
     * 사람이 직접 중단한 실패는 그 사람이 화면에서 보므로 플랫폼 알림만 남긴다(S15P31A406-444).
     */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        val app = app(operation)
        val halted = operation.actorId == null && state(operation).autoStopHalted
        val title = NotificationMessage.title("중단 실패", app.name) + if (halted) " — 수동 조치 필요" else ""
        val content =
            buildString {
                if (halted) append("자동 중단이 3번 실패해 멈췄습니다. 직접 중단하거나 사용 기간을 연장하세요.\n")
                append("실패 단계: ${FAILED_STEP_LABEL[failedStep] ?: failedStep}\n원인: $detail")
            }
        val message = NotificationMessage(title, content, detailUrl(operation))
        if (halted) {
            notificationSender.send(message, NotificationRecipients(admins = true))
        } else {
            notificationSender.record(message, NotificationRecipients(admins = true))
        }
    }

    /**
     * 중지 알림은 담당자만 받는다(9.3.7, 9.3.11). 관리자는 운영 관리 화면으로 본다(S15P31A406-444). 퇴사한 담당자 몫은 관리자에게 간다.
     * 수행자가 담당자면 담당자가 직접 운영을 중지한 것이다(S15P31A406-240). 본인이 한 일이라 메일 없이 플랫폼 알림만 남긴다.
     */
    private fun notifyStopped(operation: RunningOperation) {
        val app = app(operation)
        val actor = operation.actorId?.let { checkNotNull(entityManager.find(Member::class.java, it)) }
        val byOwner = actor != null && actor.id == app.owner.id
        val cause =
            when {
                actor == null -> "오래 쓰지 않아 중단했습니다."
                byOwner -> "운영을 중지했습니다.\n사유: ${operation.reason ?: "-"}"
                else -> "관리자가 중단했습니다.\n사유: ${operation.reason ?: "-"}"
            }
        val disposeOn = LocalDate.now(clock).plusDays(DISPOSE_AFTER_DAYS)
        // 관리자가 중단한 앱은 담당자가 고쳐 다시 배포하는 절차를 안내한다(S15P31A406-399). 확인용 배포를 하면 삭제 예정일이 미뤄진다.
        val next =
            when {
                actor == null -> "다시 쓰려면 확인용 배포를 한 뒤 공개 요청을 올리세요. 코드는 고치지 않아도 됩니다."
                byOwner -> "다시 쓰려면 확인용 배포를 한 뒤 공개 요청을 올리세요."
                else -> "다시 쓰려면 문제를 고쳐 확인용 배포를 한 뒤 공개 요청을 올리세요."
            }
        val message =
            NotificationMessage.forApp(
                NotificationMessage.title("중단", app.name),
                "$cause\n${disposeOn}에 삭제됩니다.\n$next",
                operation.appId,
            )
        val recipients = NotificationRecipients(owners = listOf(app.owner))
        if (byOwner) notificationSender.record(message, recipients) else notificationSender.send(message, recipients)
    }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun detailUrl(operation: RunningOperation) = "/services/${operation.appId}"

    /**
     * 심사 중(승인 대기)이면 공개 요청 취소를 요청한다. 보완 요청 뒤라 승인 대기가 없거나 이미 끝났으면 건너뛴다.
     * 승인 뒤 앱 DB 전환 중(`PROMOTING`)이면 되돌릴 수 없어 실행을 멈추기 전에 실패로 닫는다(9.3.6, 배포 플랫폼 ERR-ADB-12와 같은 계약).
     * 중단 작업이 시작된 뒤에는 배포 플랫폼이 승인을 거절하므로 새 전환이 생기지 않는다.
     */
    private fun cancelReview(operation: RunningOperation): StepResult {
        if (alreadyStopping(operation)) return StepResult.Next
        val review = appRuntimeRepository.findOpenReviewStatus(operation.appId) ?: return StepResult.Next
        if (review == PROMOTING) return StepResult.Fail(PROMOTING_FAILURE)
        val reason = listOfNotNull("앱 중단으로 자동 취소", operation.reason).joinToString(": ")
        return log.callStep(operation, "배포 플랫폼에 심사 취소를 요청하지 못했습니다") {
            deploymentRuntimeClient.cancelReview(operation.appId, reason, operation.actorId, operation.startedEventId)
        }
    }

    /**
     * 자동 중지만: 대상을 고른 뒤 자동 중지 대상에서 빠졌는지 다시 확인한다.
     * 주소가 닫힌 뒤라 이후로는 접속이 생기지 않고 연장은 진행 중 작업이라 막히므로, 이 뒤로는 대상이 바뀌지 않는다.
     */
    private fun confirmTarget(operation: RunningOperation): StepResult {
        if (operation.actorId != null || alreadyStopping(operation)) return StepResult.Next
        if (state(operation).autoStopTarget &&
            !lifecycleStateService.hasRecentAccess(operation.appId, LocalDate.now(clock))
        ) {
            return StepResult.Next
        }
        return StepResult.Fail("자동 중단 대상이 아닙니다(접속·연장·심사 등)")
    }

    private fun stopExecution(operation: RunningOperation): StepResult {
        // 실행 정지·DB 삭제처럼 되돌리기 어려운 단계에 들어선다는 표식. 이 뒤로는 앞 단계가 작업을 실패로 닫지 않는다.
        progress.markStopped(operation)
        val app = runtime(operation)
        if (!app.hasExecution) return StepResult.Next
        return log.callStep(operation, "배포 플랫폼에 실행 정지를 요청하지 못했습니다", { StepResult.Retry(it) }) {
            app.environments.forEach { deploymentRuntimeClient.setExecution(app.appId, it, running = false, operation.startedEventId) }
        }
    }

    private fun revokeAccess(operation: RunningOperation): StepResult =
        log.callStep(operation, "데이터 권한을 회수하지 못했습니다", { StepResult.Retry(it) }) { appRuntimeRepository.revokeDataAccess(operation.appId) }

    private fun precheck(operation: RunningOperation): StepResult {
        if (alreadyStopping(operation) ||
            !appRuntimeRepository.hasAppDatabase(operation.appId) ||
            appBackup.findBackup(operation) != null
        ) {
            return StepResult.Next
        }
        // 실행을 멈추기 전에 배포 플랫폼에 백업 대상을 확인받는다. 멈춘 뒤에 막히면 주소가 닫힌 채 재시도만 한다(S15P31A406-350).
        try {
            deploymentRuntimeClient.precheckStop(operation.appId, operation.startedEventId)
        } catch (e: DeploymentRejectedException) {
            log.warn("앱 DB 백업 사전 점검에서 배포 플랫폼이 거절했습니다. appId={} reason={}", operation.appId, e.reason)
            return StepResult.Fail(e.reason)
        } catch (e: Exception) {
            log.error("앱 DB 백업 사전 점검에 실패했습니다. appId={}", operation.appId, e)
            return StepResult.Fail("앱 DB 백업 사전 점검에 실패했습니다")
        }
        return log.callStep(operation, "앱 DB 백업 사전 점검에 실패했습니다") { appBackup.precheck(operation.appId, BackupTarget.APP_DB) }
    }

    private fun quiesce(operation: RunningOperation): StepResult =
        log.callStep(operation, "실행 정지 반영과 쓰기 차단을 기다립니다", { StepResult.Retry(it) }) {
            deploymentRuntimeClient.quiesceApp(operation.appId, operation.startedEventId)
        }

    private fun backup(operation: RunningOperation): StepResult {
        if (!appRuntimeRepository.hasAppDatabase(operation.appId) || appBackup.findBackup(operation) != null) return StepResult.Next
        return log.callStep(operation, "앱 DB 백업에 실패했습니다", { StepResult.Retry(it) }) {
            appBackup.backup(operation, BackupTarget.APP_DB)
        }
    }

    private fun deleteData(operation: RunningOperation): StepResult =
        log.callStep(operation, "백업한 앱 DB를 삭제하지 못했습니다", { StepResult.Retry(it) }) {
            deploymentRuntimeClient.deleteAppDatabases(
                operation.appId,
                appBackup.findBackup(operation),
                operation.startedEventId,
            )
        }

    /** 이 작업이 이미 실행 정지를 요청했는지. 리더가 바뀌어 다시 실행할 때 앞 단계를 건너뛰는 기준이다. */
    private fun alreadyStopping(operation: RunningOperation): Boolean = progress.findStopped(operation) != null

    private fun state(operation: RunningOperation): LifecycleState =
        checkNotNull(lifecycleStateService.find(operation.appId, LocalDate.now(clock))) { "앱이 없습니다. appId=${operation.appId}" }

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private companion object {
        /** 중단이 끝난 뒤 삭제까지의 날 수(기능 명세서 9.3.9, `S + 90`) */
        const val DISPOSE_AFTER_DAYS = 90L

        const val PROMOTING = "PROMOTING"
        const val PROMOTING_FAILURE = "공개 승인한 앱 DB를 전환하는 중이라 중단할 수 없습니다. 전환이 끝난 뒤 다시 중단하세요"

        val FAILED_STEP_LABEL =
            mapOf(
                "CANCEL_REVIEW" to "심사 취소",
                // 지난 기록의 실패 단계(2단계 전 중지는 백업했음)
                "PRECHECK" to "사전 점검",
                // 지난 기록의 실패 단계(서빙 전환 단계는 인증 서버가 맡으며 없앰)
                "STOP_SERVING" to "서빙 전환",
                "BACKUP" to "백업",
                "CONFIRM_TARGET" to "자동 중단 대상 확인",
            )
    }
}
