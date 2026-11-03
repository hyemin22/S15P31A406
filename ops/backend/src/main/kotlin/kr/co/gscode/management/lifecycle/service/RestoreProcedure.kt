package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.backup.AppBackup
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
 * 백업 복구 절차(기능 명세서 9.3.12). 관리자가 비활성(`DISPOSED`) 앱을 백업 삭제일 전날까지 복구한다(LC-04).
 *
 * 사전 점검 → 데이터 복구 순서로 진행하고 중단(`STOPPED`)이 된다. 앱 주소·실행 자원은 비활성화 때 지우지 않았으므로(9.3.9) 데이터만 되살리고,
 * 관리자가 재시작(OPS-07)하면 다시 쓸 수 있다. 쓰는 백업은 마지막 비활성화(`DISPOSED`) 기록의 백업이고, 없으면(백업할 데이터가 없던 앱) 데이터 복구를 건너뛴다.
 * 데이터 복구는 한 트랜잭션이라 실패하면 아무것도 바뀌지 않고, 다시 실행해도 같은 결과다(테이블을 지우고 다시 만듦).
 * 알림은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보낸다.
 */
@Component
class RestoreProcedure(
    private val appBackup: AppBackup,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.RESTORE

    override val steps =
        listOf(
            OperationStep("PRECHECK", ::precheck),
            OperationStep("RESTORE_DATA", ::restoreData),
        )

    /** 중단 상태로 돌린다. 복구한 날부터 다시 90일 뒤 최종 삭제 대상이 된다. */
    override fun complete(operation: RunningOperation): Completion {
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.STOPPED)
        val app = app(operation)
        val actor = operation.actorId?.let { checkNotNull(entityManager.find(Member::class.java, it)) }
        notificationSender.send(
            NotificationMessage.forApp(
                NotificationMessage.title("비활성 복구", app.name),
                "관리자가 백업으로 복구했습니다. 앱은 중단 상태이고, 재시작하면 다시 쓸 수 있습니다.\n" +
                    "복구한 관리자: ${actor?.name ?: "-"}\n삭제 예정일: ${LocalDate.now(clock).plusDays(STOPPED_DAYS)}",
                operation.appId,
            ),
            // 복구한 관리자는 화면에서 결과를 보므로 담당자만 받는다(S15P31A406-444).
            NotificationRecipients(owners = listOf(app.owner)),
        )
        return Completion(backupKey = backupKey(operation))
    }

    /**
     * 실패 알림(9.3.12, 9.4.1): 관리자에게 원인을 플랫폼 알림으로 남긴다. 데이터 복구는 한 트랜잭션이라 바뀐 것이 없다.
     * 복구한 관리자가 운영 관리 상세에서 실패를 보므로 외부로 보내지 않는다(S15P31A406-444).
     */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        notificationSender.record(
            NotificationMessage.forApp(
                NotificationMessage.title("비활성 복구 실패", app(operation).name),
                "실패 단계: ${FAILED_STEP_LABEL[failedStep] ?: failedStep}\n원인: $detail\n" +
                    "앱은 비활성 상태로 남아 있고, 백업 삭제일 전날까지 다시 복구할 수 있습니다.",
                operation.appId,
            ),
            NotificationRecipients(admins = true),
        )
    }

    /** 복구할 수 있는 앱인지, 같은 이름·도메인의 다른 앱이 없는지, 백업이 있으면 백업 파일과 복구할 테이블을 확인한다. */
    private fun precheck(operation: RunningOperation): StepResult {
        val state = state(operation)
        if (!state.restorable) return StepResult.Fail("복구할 수 있는 비활성 앱이 아닙니다")
        if (appRuntimeRepository.isNameOrDomainTaken(operation.appId)) {
            return StepResult.Fail("같은 이름이나 도메인을 쓰는 다른 앱이 있어 복구할 수 없습니다")
        }
        val key = backupKey(operation) ?: return StepResult.Next
        return log.callStep(operation, "백업 파일이나 복구할 테이블을 확인하지 못했습니다") {
            appBackup.precheckRestore(operation.appId, key, restoreTarget(key))
        }
    }

    /** 백업으로 앱 데이터를 되살린다. 백업이 없으면 건너뛴다. */
    private fun restoreData(operation: RunningOperation): StepResult {
        val key = backupKey(operation) ?: return StepResult.Next
        return log.callStep(operation, "백업으로 데이터를 되살리지 못했습니다") {
            appBackup.restore(operation.appId, key, restoreTarget(key))
        }
    }

    /**
     * 되살릴 백업의 형식. 이 복구(LC-04)는 이전 정책의 비활성 앱에만 남아 있고, 그 백업은 공용 DB 앱 전용 테이블 덤프(`backup/`)다.
     * 지금 판정의 백업 대상은 앱 DB 행만 보고 `APP_DB`가 될 수 있어, 백업 키로 정한다.
     */
    private fun restoreTarget(key: String): BackupTarget =
        if (key.startsWith("stopped/")) BackupTarget.APP_DB else BackupTarget.SHARED_DB_TABLES

    private fun backupKey(operation: RunningOperation): String? = appRuntimeRepository.findDisposedBackupKey(operation.appId)

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun state(operation: RunningOperation): LifecycleState =
        checkNotNull(lifecycleStateService.find(operation.appId, LocalDate.now(clock))) { "앱이 없습니다. appId=${operation.appId}" }

    private companion object {
        /** 중단 뒤 비활성화까지의 날 수(기능 명세서 9.3.9) */
        const val STOPPED_DAYS = 90L

        val FAILED_STEP_LABEL =
            mapOf(
                "PRECHECK" to "사전 점검",
                "RESTORE_DATA" to "데이터 복구",
            )
    }
}
