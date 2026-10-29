package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.SharedAppTables
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.AppRuntime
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
 * 폐기 절차(기능 명세서 9.3.9, ADR 0033). 중지 30일이 지난 앱을 00:30 정리 배치가 시작한다(수동 폐기 API는 없음).
 *
 * 사전 점검 → 백업 → 자원 제거 → 앱 데이터 삭제 순서로 진행하고 `DISPOSED`가 된다. 백업 전에 실패하면 아무것도 지우지 않는다.
 * 자원 제거·데이터 삭제가 실패하면 `STOPPED`를 유지하고 다음 날 다시 폐기하는데, 이번 중지 뒤에 만든 폐기 백업이 있으면 다시 만들지 않고 그 백업을 쓴다
 * (이미 일부를 지운 데이터로 새 백업을 만들지 않기 위해). 그래서 백업 뒤 실패하면 실패 기록(`DISPOSE_FAILED`)에도 백업 키를 남긴다([failureBackupKey]).
 * 백업은 지우지 않고 S3 수명 주기가 만든 날부터 지운다. 데이터 권한은 중지 때 이미 회수됐다(9.3.6).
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
            OperationStep("PRECHECK", ::precheck),
            OperationStep("BACKUP", ::backup),
            OperationStep("DELETE_RESOURCES", ::deleteResources),
            OperationStep("DELETE_DATA", ::deleteData),
        )

    override fun complete(operation: RunningOperation): Completion {
        val backupKey = backupOf(operation)
        appRuntimeRepository.updateStatus(operation.appId, AppStatus.DISPOSED)
        notifyDisposed(operation, backupKey?.let { appRuntimeRepository.findBackupMadeOn(operation.appId, it) ?: LocalDate.now(clock) })
        return Completion(backupKey = backupKey)
    }

    override fun failureBackupKey(operation: RunningOperation): String? = backupOf(operation)

    /** 실패 알림(9.3.9, 9.4.1): 관리자에게 원인을 보낸다. 다음 정리 배치에서 다시 폐기한다. */
    override fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) {
        val removed = failedStep in AFTER_BACKUP_STEPS
        notificationSender.send(
            NotificationMessage.forApp(
                NotificationMessage.title("비활성 실패", app(operation).name),
                buildString {
                    append("실패 단계: ${FAILED_STEP_LABEL[failedStep] ?: failedStep}\n원인: $detail\n")
                    append("앱은 중단 상태로 남아 있고, 다음 정리 배치(00:30)에서 다시 비활성화합니다.")
                    if (removed) append(" 이미 지운 자원·데이터는 되돌릴 수 없으니, 재시작하지 말고 비활성화가 끝나기를 기다리세요.")
                },
                operation.appId,
            ),
            NotificationRecipients(admins = true),
        )
    }

    /**
     * 폐기 알림: 담당자와 관리자에게 백업 삭제 예정일(백업을 만든 날 + 90)을 보낸다. 퇴사한 담당자 몫은 관리자에게 간다.
     * 다시 폐기해 앞선 시도의 백업을 썼으면 그 시도의 날부터 센다(S3 수명 주기가 만든 날부터 셈).
     *
     * @param backupMadeOn 백업을 만든 날. 백업이 없으면 null
     */
    private fun notifyDisposed(
        operation: RunningOperation,
        backupMadeOn: LocalDate?,
    ) {
        val app = app(operation)
        val backup =
            if (backupMadeOn != null) {
                "백업 삭제 예정일: ${backupMadeOn.plusDays(BACKUP_KEPT_DAYS)}(그 전까지 관리자에게 복원을 요청할 수 있습니다)"
            } else {
                "백업: 없음"
            }
        notificationSender.send(
            NotificationMessage.forApp(
                NotificationMessage.title("비활성", app.name),
                "중단 후 30일이 지나 비활성으로 바꿨습니다.\n앱 주소·실행 자원과 앱 데이터를 지웠고, 되돌릴 수 없습니다.\n$backup",
                operation.appId,
            ),
            NotificationRecipients(owners = listOf(app.owner), admins = true),
        )
    }

    /** 백업 대상이 있으면 대상 접속과 S3 쓰기를 확인한다. 쓸 백업이 이미 있으면(다시 실행) 건너뛴다. */
    private fun precheck(operation: RunningOperation): StepResult {
        val target = state(operation).backupTarget
        if (target == BackupTarget.NONE || backupOf(operation) != null) return StepResult.Next
        return log.callStep(operation, "백업 사전 점검(대상 접속, S3 쓰기)에 실패했습니다") { appBackup.precheck(operation.appId, target) }
    }

    /** 백업하고 검증한다. 쓸 백업이 이미 있으면 건너뛴다. */
    private fun backup(operation: RunningOperation): StepResult {
        val target = state(operation).backupTarget
        if (target == BackupTarget.NONE || backupOf(operation) != null) return StepResult.Next
        return log.callStep(operation, "백업하지 못했습니다") { appBackup.backup(operation, target) }
    }

    /** 두 환경의 실행 자원과 주소, 정적 앱 파일을 한 번에 지운다. 배포가 없는 앱은 지울 것이 없어 통과한다. */
    private fun deleteResources(operation: RunningOperation): StepResult {
        val app = runtime(operation)
        if (app.environments.isEmpty()) return StepResult.Next
        return log.callStep(operation, "배포 플랫폼에 자원 제거를 요청하지 못했습니다") { deploymentRuntimeClient.deleteResources(app.appId) }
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

    /**
     * 이 폐기에 쓸 백업: 이 작업에서 만든 백업, 없으면 이번 중지 뒤의 앞선 폐기 시도에서 만든 백업.
     * 백업 대상이 없는 앱은 조회하지 않는다(S3 장애가 백업이 필요 없는 앱의 폐기를 막지 않게).
     */
    private fun backupOf(operation: RunningOperation): String? {
        if (state(operation).backupTarget == BackupTarget.NONE) return null
        return appBackup.findBackup(operation) ?: appRuntimeRepository.findDisposeBackupSinceStop(operation.appId)
    }

    private fun app(operation: RunningOperation): App =
        checkNotNull(entityManager.find(App::class.java, operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun runtime(operation: RunningOperation): AppRuntime =
        checkNotNull(appRuntimeRepository.find(operation.appId)) { "앱이 없습니다. appId=${operation.appId}" }

    private fun state(operation: RunningOperation): LifecycleState =
        checkNotNull(lifecycleStateService.find(operation.appId, LocalDate.now(clock))) { "앱이 없습니다. appId=${operation.appId}" }

    private companion object {
        /** 백업을 만든 뒤 지우기까지의 날 수(기능 명세서 9.3.9, S3 수명 주기) */
        const val BACKUP_KEPT_DAYS = 90L

        /** 백업 뒤 단계. 여기서 실패하면 이미 지운 것이 있을 수 있다. */
        val AFTER_BACKUP_STEPS = setOf("DELETE_RESOURCES", "DELETE_DATA")

        val FAILED_STEP_LABEL =
            mapOf(
                "PRECHECK" to "사전 점검",
                "BACKUP" to "백업",
                "DELETE_RESOURCES" to "자원 제거",
                "DELETE_DATA" to "데이터 삭제",
                // 지난 기록의 실패 단계(2단계 전 폐기)
                "TAG_BACKUP" to "백업 폐기 표시",
            )
    }
}
