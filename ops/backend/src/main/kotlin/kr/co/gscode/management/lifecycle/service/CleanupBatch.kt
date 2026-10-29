package kr.co.gscode.management.lifecycle.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.usage.service.AccessSyncService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 00:30 정리 배치(기능 명세서 0.5). 리더만 실행하고, 다음 순서로 진행한다.
 * 1. 접속 반영(9.2.1, 관측 담당의 [AccessSyncService])
 * 2. 현업자 알림(9.3.2)
 * 3. 관리자 알림(9.3.3)
 * 4. 자동 중지(9.3.7)
 * 5. 폐기 예고(9.3.8)
 * 6. 폐기(9.3.9). 중지 30일 뒤이고, 2단계(ADR 0033) 전에 보관된 앱도 넘긴다.
 * 7. 최종 정리(9.3.13). 비활성 앱의 백업 삭제일에 실행 자원을 지운다.
 * 8. 100일 지난 접속 기록 삭제(9.2.1, [AccessSyncService]). 실패해도 다른 단계에 영향이 없다.
 *
 * 접속 반영이 실패했거나 최근 30일에 수집 공백일이 있으면 현업자 알림과 자동 중지는 건너뛴다(관리자 알림·폐기 예고·폐기·최종 정리는 이미 중지된 앱이 대상이라 진행).
 * 대상은 시작할 때 한 번 고르고, 알림은 앱 행을 잠근 뒤 다시 확인해 기록과 알림을 한 트랜잭션으로 남긴다.
 * 중지·폐기는 시작 기록만 남기고 [OperationExecutor]가 진행한다. 한 앱이 실패해도 나머지 앱은 계속한다.
 * 같은 날 다시 실행해도 알림은 유효한 알림이 있으면, 작업은 진행 중이거나 상태가 바뀌었으면 건너뛰므로 중복되지 않는다.
 * 그래서 00:30에 리더가 없었거나 서버가 꺼져 있었으면 그날 나중에 따라잡는다([runDaily]).
 */
@Component
class CleanupBatch(
    private val leaderElection: LeaderElection,
    private val accessSyncService: AccessSyncService,
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val appOperationLock: AppOperationLock,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
    private val operationStarter: OperationStarter,
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val transactionTemplate: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 이 인스턴스가 정리 배치를 마지막으로 실행한 날(KST). 메모리에만 두므로 리더가 바뀌면 새 리더가 그날 한 번 더 실행할 수 있다. */
    @Volatile
    private var lastRunDate: LocalDate? = null

    /**
     * 10분마다 확인해, 리더이고 00:30(KST)이 지났는데 오늘 아직 실행하지 않았으면 실행한다.
     * 00:30에 리더가 아니었거나(배포 교체 중) 서버가 꺼져 있었어도 그날 안에 따라잡는다.
     * 앱 목록 조회처럼 모든 앱에 걸린 단계가 예외로 끝나면 실행하지 않은 것으로 두고 다음 확인 때 다시 실행한다(각 단계는 다시 실행해도 안전함).
     */
    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Seoul")
    fun runDaily() {
        if (!leaderElection.isLeader()) return
        val now = LocalDateTime.now(clock)
        val today = now.toLocalDate()
        if (now.toLocalTime().isBefore(START_TIME) || lastRunDate == today) return
        try {
            run(today)
            lastRunDate = today
        } catch (e: Exception) {
            log.error("정리 배치를 마치지 못했습니다. 다음 확인 때 다시 실행합니다. today={}", today, e)
        }
    }

    /**
     * 정리 배치를 한 번 실행한다.
     *
     * @param today KST 기준 오늘
     */
    fun run(today: LocalDate) {
        val access = accessSyncService.sync(today)
        if (!access.autoCleanupAllowed) {
            log.warn("접속 반영 실패 또는 수집 공백일이 있어 현업자 알림·자동 중단을 건너뜁니다. success={}, gapDates={}", access.success, access.gapDates)
        }
        val states = lifecycleStateRepository.findUndisposed(today)
        if (access.autoCleanupAllowed) {
            states.filter { it.inactive && it.notifiedOn == null }.forEach { each(it, "현업자 알림") { notifyOwner(it.appId, today) } }
        }
        states.filter { it.adminNotificationDue(today) }.forEach { each(it, "관리자 알림") { notifyAdmins(it.appId, today) } }
        if (access.autoCleanupAllowed) {
            states.filter { it.autoStopTarget && !it.autoStopHalted }.forEach { each(it, "자동 중단") { startAutoStop(it.appId, today) } }
        }
        states.filter { it.disposeNoticeDue }.forEach { each(it, "비활성 예고") { notifyDisposal(it.appId, today) } }
        states.filter { it.status in DISPOSABLE && it.nextStageReached(today) }.forEach { start(it, Operation.DISPOSE) }
        lifecycleStateRepository.findPurgeDue(today).filter { it.purgeDue(today) }.forEach { each(it, "최종 정리") { purge(it.appId, today) } }
        accessSyncService.deleteExpired(today)
    }

    /**
     * 현업자 알림(9.3.2): `OWNER_NOTIFIED`(응답 기한 = 오늘 + 7일)와 알림을 한 트랜잭션으로 남긴다.
     * 담당자가 퇴사했으면 알림은 관리자에게 가고, 기록에 담당 변경·연장이 필요하다고 남긴다.
     */
    private fun notifyOwner(
        appId: Long,
        today: LocalDate,
    ) {
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.inactive || state.notifiedOn != null) return@executeWithoutResult
            val app = app(appId)
            val respondUntil = today.plusDays(RESPOND_DAYS)
            val ownerRetired = app.owner.status != MemberStatus.ACTIVE
            lifecycleEventRecorder.record(
                LifecycleEvent(
                    app = app,
                    type = LifecycleEventType.OWNER_NOTIFIED,
                    // 수신자를 남긴다(0.3). 담당자가 퇴사했으면 알림은 관리자에게 간다.
                    detail =
                        if (ownerRetired) {
                            "수신: 관리자(담당자 퇴사, 담당 변경 또는 연장 필요)"
                        } else {
                            "수신: 담당자 ${app.owner.name}(${app.owner.employeeNo})"
                        },
                    respondUntil = respondUntil,
                ),
            )
            val lastAccess =
                app.lastAccessedAt
                    ?.atZoneSameInstant(clock.zone)
                    ?.toLocalDate()
                    ?.toString() ?: "접속 없음"
            notificationSender.send(
                NotificationMessage.forApp(
                    NotificationMessage.title("사용 확인", app.name),
                    "${app.name}이(가) 30일간 사용되지 않았습니다.\n마지막 접속: $lastAccess\n응답 기한: $respondUntil\n" +
                        "응답 기한까지 사용 기간을 연장하거나 앱을 쓰지 않으면 자동으로 중단하고, 중단 30일 뒤 데이터를 백업한 뒤 지우고 비활성으로 바꿉니다.",
                    appId,
                ),
                // 담당자가 퇴사했으면 모든 관리자에게 돌린다(기본 동작).
                NotificationRecipients(owners = listOf(app.owner)),
            )
        }
    }

    /** 관리자 알림(9.3.3): 알림 3일 뒤에도 응답이 없으면 모든 관리자에게 알리고 `ADMIN_NOTIFIED`를 남긴다. */
    private fun notifyAdmins(
        appId: Long,
        today: LocalDate,
    ) {
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.adminNotificationDue(today)) return@executeWithoutResult
            val app = app(appId)
            lifecycleEventRecorder.record(appId, LifecycleEventType.ADMIN_NOTIFIED, actorId = null)
            val owner = app.owner
            val retired = if (owner.status == MemberStatus.ACTIVE) "" else " · 퇴사"
            notificationSender.send(
                NotificationMessage.forApp(
                    NotificationMessage.title("무응답", app.name),
                    "담당자가 3일간 응답하지 않았습니다.\n담당자: ${owner.name}(${owner.employeeNo})$retired\n" +
                        "응답 기한: ${state.respondUntil}\n응답 기한이 지나면 자동으로 중단합니다. 담당 변경이나 연장이 필요하면 상세에서 처리하세요.",
                    appId,
                ),
                NotificationRecipients(admins = true),
            )
        }
    }

    /**
     * 폐기 예고(9.3.8): 앱 행을 잠근 뒤 아직 예고 대상인지 다시 확인하고, `DISPOSE_NOTIFIED`와 알림을 한 트랜잭션으로 남긴다.
     * 이번 중지 뒤에 한 번만 보낸다(같은 날 다시 실행해도 기록이 있어 건너뜀). 담당자가 퇴사했으면 그 몫은 관리자에게 간다.
     */
    private fun notifyDisposal(
        appId: Long,
        today: LocalDate,
    ) {
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.disposeNoticeDue) return@executeWithoutResult
            val app = app(appId)
            lifecycleEventRecorder.record(appId, LifecycleEventType.DISPOSE_NOTIFIED, actorId = null)
            notificationSender.send(
                NotificationMessage.forApp(
                    NotificationMessage.title("비활성 예고", app.name),
                    "중단된 앱을 ${state.nextStageOn}에 비활성으로 바꿉니다.\n" +
                        "비활성으로 바꾸면 앱 데이터를 백업한 뒤 지웁니다. 백업은 90일 보관하고, 그동안 관리자가 백업으로 복구할 수 있습니다.\n" +
                        "계속 쓰려면 비활성 예정일 전에 관리자에게 재시작을 요청하세요.",
                    appId,
                ),
                NotificationRecipients(owners = listOf(app.owner), admins = true),
            )
        }
    }

    /**
     * 자동 중지(9.3.7): 앱 행을 잠근 뒤 아직 자동 중지 대상인지 다시 확인하고 시작한다.
     * 대상을 고른 뒤 연장·접속·공개 심사 요청이 생겼으면 시작하지 않는다(심사를 자동 취소하지 않게).
     */
    private fun startAutoStop(
        appId: Long,
        today: LocalDate,
    ) {
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.autoStopTarget || state.autoStopHalted) return@executeWithoutResult
            val result = operationStarter.start(appId, Operation.STOP, actorId = null, reason = AUTO_STOP_REASON)
            if (result !is StartResult.Started) log.info("정리 배치가 자동 중단을 시작하지 않았습니다. appId={}, result={}", appId, result)
        }
    }

    /**
     * 최종 정리(9.3.13): 백업 삭제일이 된 비활성 앱의 실행 자원(두 환경의 pod·주소, 정적 파일, 앱 환경 변수)과 앱 설정을 지우고,
     * 앱 행을 잠근 뒤 아직 대상인지 다시 확인해 `PURGED`와 관리자 알림을 한 트랜잭션으로 남긴다. 이 뒤로는 복구할 수 없고,
     * 배포 플랫폼이 이름·도메인을 다른 앱에 준다. 복구는 백업 삭제일 전날까지만 시작할 수 있어 지우는 동안 새 복구가 시작되지 않는다.
     * 지우기는 멱등이라 기록 전에 실패하면 다음 날 처음부터 다시 지운다.
     */
    private fun purge(
        appId: Long,
        today: LocalDate,
    ) {
        deploymentRuntimeClient.deleteResources(appId)
        deploymentRuntimeClient.deleteConfig(appId)
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.purgeDue(today)) return@executeWithoutResult
            lifecycleEventRecorder.record(appId, LifecycleEventType.PURGED, actorId = null)
            notificationSender.send(
                NotificationMessage.forApp(
                    NotificationMessage.title("최종 정리", app(appId).name),
                    "백업 삭제일이 되어 앱 주소·실행 자원을 지웠습니다.\n더는 복구할 수 없고, 앱 이름·도메인은 다른 앱이 쓸 수 있습니다.",
                    appId,
                ),
                NotificationRecipients(admins = true),
            )
        }
    }

    /** 앱 행을 잠그고 파생 상태를 다시 읽는다. 앱이 없거나 작업이 진행 중이면 null(알림을 건너뜀). */
    private fun lockAndFind(
        appId: Long,
        today: LocalDate,
    ): LifecycleState? {
        if (appOperationLock.lock(appId) !is AppLockResult.Acquired) return null
        return lifecycleStateRepository.findByAppIds(listOf(appId), today).firstOrNull()
    }

    /** 자동 작업(수행자 없음)의 시작 기록을 남긴다. 진행 중이거나 상태가 바뀌었으면 시작하지 않는다. */
    private fun start(
        state: LifecycleState,
        operation: Operation,
        reason: String? = null,
    ) = each(state, "자동 ${operation.name}") {
        val result = operationStarter.start(state.appId, operation, actorId = null, reason = reason)
        if (result !is StartResult.Started) {
            log.info(
                "정리 배치가 작업을 시작하지 않았습니다. appId={}, operation={}, result={}",
                state.appId,
                operation,
                result,
            )
        }
    }

    private inline fun each(
        state: LifecycleState,
        step: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.error("정리 배치의 {} 단계에서 실패했습니다. 다음 날 다시 시도합니다. appId={}", step, state.appId, e)
        }
    }

    /** 비활성이고 알림 뒤 3일이 지났는데 그 알림에 대한 관리자 알림이 없다(9.3.3). */
    private fun LifecycleState.adminNotificationDue(today: LocalDate): Boolean =
        inactive && !adminNotified && notifiedOn?.plusDays(ADMIN_NOTIFY_AFTER_DAYS)?.isAfter(today) == false

    /** 다음 단계 예정일(중지면 폐기 예정일 `S + 30`)이 오늘이거나 지났다. */
    private fun LifecycleState.nextStageReached(today: LocalDate): Boolean = nextStageOn?.isAfter(today) == false

    private fun app(appId: Long): App = checkNotNull(entityManager.find(App::class.java, appId)) { "앱이 없습니다. appId=$appId" }

    private companion object {
        /** 현업자 알림의 응답 기한(기능 명세서 9.3.2, 오늘 + 7일) */
        const val RESPOND_DAYS = 7L

        /** 현업자 알림 뒤 관리자에게 알리기까지의 날 수(9.3.3) */
        const val ADMIN_NOTIFY_AFTER_DAYS = 3L

        /** 정리 배치를 시작하는 시각(기능 명세서 0.5, KST) */
        val START_TIME: LocalTime = LocalTime.of(0, 30)

        /** 자동 중지 사유(9.3.7) */
        const val AUTO_STOP_REASON = "무응답"

        /** 폐기할 수 있는 상태. `ARCHIVED`는 2단계(ADR 0033) 전에 보관된 앱이다. */
        val DISPOSABLE = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
    }
}
