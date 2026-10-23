package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.SharedAppTables
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * 폐기 절차(기능 명세서 9.3.9). 보관 60일이 지난 앱을 00:30 정리 배치가 시작한다(수동 폐기 API는 없음).
 *
 * 앱 데이터(공용 DB의 앱 전용 테이블 또는 `FE_BE_DB`의 DB 볼륨)와 앱 설정을 지우고, 백업에 폐기 태그를 단 뒤 `DISPOSED`가 된다.
 * 백업은 지우지 않고 S3 수명 주기가 태그 기준 90일 뒤 지운다. 지운 데이터는 되돌릴 수 없으므로 일부만 지우고 실패하면 그대로 실패로 닫고
 * `ARCHIVED`를 유지하며, 다음 날 다시 폐기하면 이어서 지운다(모두 멱등). 데이터 권한은 중지 때 이미 회수됐다(9.3.6).
 * 알림은 결과 기록과 같은 트랜잭션에서 보낸다. 성공은 [complete], 실패는 [failed]에서 보낸다.
 */
@Component
class DisposeProcedure(
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val sharedAppTables: SharedAppTables,
    private val appBackup: AppBackup,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
) : OperationProcedure {
    private val log = LoggerFactory.getLogger(javaClass)

    override val operation = Operation.DISPOSE

    override val steps =
        listOf(
            OperationStep("DELETE_DATA", ::deleteData),
            OperationStep("TAG_BACKUP", ::tagBackup),
        )

    override fun complete(operation: RunningOperation): Completion {
        val hasBackup = state(operation).latestBackup != null
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.DISPOSED)
        notifyDisposed(operation, hasBackup)
        return Completion()
    }

    /** 실패 알림(9.3.9, 9.4.1): 관리자에게 원인을 보낸다. 다음 정리 배치에서 다시 폐기한다. */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("폐기 실패", app(operation).name),
                "실패 단계: ${FAILED_STEP_LABEL[failedStep] ?: failedStep}\n원인: $detail\n" +
                    "앱은 보관 상태로 남아 있고, 다음 정리 배치(00:30)에서 다시 폐기합니다. 이미 지운 데이터는 되돌릴 수 없습니다.",
                detailUrl(operation),
            ),
            NotificationRecipients(admins = true),
        )
    }

    /** 폐기 알림: 담당자와 관리자에게 백업 삭제 예정일(`P + 90`)을 보낸다. 퇴사한 담당자 몫은 관리자에게 간다. */
    private fun notifyDisposed(
        operation: RunningOperation,
        hasBackup: Boolean,
    ) {
        val app = app(operation)
        val backup =
            if (hasBackup) {
                "백업 삭제 예정일: ${LocalDate.now(clock).plusDays(BACKUP_KEPT_DAYS)}"
            } else {
                "백업: 없음"
            }
        notificationSender.send(
            NotificationMessage(
                NotificationMessage.title("폐기", app.name),
                "보관 후 60일이 지나 폐기했습니다.\n앱 데이터와 설정을 지웠고, 되돌릴 수 없습니다.\n$backup",
                detailUrl(operation),
            ),
            NotificationRecipients(owners = listOf(app.owner), admins = true),
        )
    }

    /** 백업 대상에 따라 앱 데이터를 지우고, 앱 설정 삭제를 요청한다. */
    private fun deleteData(operation: RunningOperation): StepResult {
        val appId = operation.appId
        val data =
            when (state(operation).backupTarget) {
                BackupTarget.SHARED_DB_TABLES ->
                    log.callStep(operation, "공용 DB의 앱 전용 테이블을 지우지 못했습니다") { sharedAppTables.drop(appId) }
                BackupTarget.POD_DB ->
                    log.callStep(operation, "배포 플랫폼에 데이터 볼륨 삭제를 요청하지 못했습니다") { deploymentRuntimeClient.deleteDataVolume(appId) }
                BackupTarget.NONE -> StepResult.Next
            }
        if (data != StepResult.Next) return data
        return log.callStep(operation, "배포 플랫폼에 앱 설정 삭제를 요청하지 못했습니다") { deploymentRuntimeClient.deleteConfig(appId) }
    }

    private fun tagBackup(operation: RunningOperation): StepResult =
        log.callStep(operation, "백업에 폐기 표시를 하지 못했습니다") { appBackup.tagDisposed(operation.appId) }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun state(operation: RunningOperation): LifecycleState =
        checkNotNull(lifecycleStateService.find(operation.appId, LocalDate.now(clock))) { "앱이 없습니다. appId=${operation.appId}" }

    private fun detailUrl(operation: RunningOperation) = "/services/${operation.appId}"

    private companion object {
        /** 폐기한 뒤 백업을 지우기까지의 날 수(기능 명세서 9.3.9, `P + 90`) */
        const val BACKUP_KEPT_DAYS = 90L

        val FAILED_STEP_LABEL =
            mapOf(
                "DELETE_DATA" to "데이터 삭제",
                "TAG_BACKUP" to "백업 폐기 표시",
            )
    }
}
