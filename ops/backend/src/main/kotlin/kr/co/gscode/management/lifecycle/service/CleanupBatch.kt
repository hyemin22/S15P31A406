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
 * 2. 중단 예고(9.3.2). 중단 7일 전(미접속 23일째)에 담당자와 관리자에게 알린다.
 * 3. 자동 중단(9.3.7). 예고 7일 뒤이고 미접속 30일이 지났을 때
 * 4. 삭제 예고(9.3.8). 삭제 7일 전에 담당자와 관리자에게 알린다.
 * 5. 삭제(9.3.9). 중단 90일 뒤(예고가 늦었으면 예고 7일 뒤)이고, 이전 보관 앱도 같은 기한을 적용한다.
 * 6. 이전 비활성 앱 삭제(9.3.14). 복구 기한이 끝난 앱을 같은 삭제 작업으로 지운다.
 * 7. 100일 지난 접속 기록 삭제(9.2.1, [AccessSyncService]). 실패해도 다른 단계에 영향이 없다.
 *
 * 접속 반영이 실패했거나 최근 30일에 수집 공백일이 있으면 중단 예고와 자동 중단은 건너뛴다(삭제 예고·삭제는 이미 중단된 앱이 대상이라 진행).
 * 대상은 시작할 때 한 번 고르고, 알림은 앱 행을 잠근 뒤 다시 확인해 기록과 알림을 한 트랜잭션으로 남긴다.
 * 중지·폐기는 시작 기록만 남기고 [OperationExecutor]가 진행한다. 한 앱이 실패해도 나머지 앱은 계속한다.
 * 같은 날 다시 실행해도 알림은 유효한 알림이 있으면, 작업은 진행 중이거나 상태가 바뀌었으면 건너뛰므로 중복되지 않는다.
 * 오늘 이미 시작했다가 실패한 자동 중단도 다시 시작하지 않고 다음 날 시도한다(실패 3회는 날마다 한 번씩 쌓인다).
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
            states.filter { it.inactive && it.notifiedOn == null }.forEach { each(it, "중단 예고") { notifyOwner(it.appId, today) } }
            states.filter { it.autoStopTarget && !it.autoStopHalted }.forEach { each(it, "자동 중단") { startAutoStop(it.appId, today) } }
        }
        lifecycleStateRepository.findDisposeNoticeDue(today).forEach { each(it, "삭제 예고") { notifyDisposal(it.appId, today) } }
        states.filter { it.status in DISPOSABLE && it.nextStageReached(today) }.forEach { startDispose(it, today) }
        lifecycleStateRepository
            .findPurgeDue(
                today,
            ).filter { it.purgeDue(today) }
            .forEach { each(it, "이전 비활성 앱 삭제") { purge(it.appId, today) } }
        accessSyncService.deleteExpired(today)
    }

    /**
     * 중단 예고(9.3.2): `OWNER_NOTIFIED`(응답 기한 = 중단 예정일)와 알림을 한 트랜잭션으로 남긴다.
     * 중단 예정일은 오늘 + 7일이고, 미접속 30일째(감지일)가 더 늦으면 그날이다. 알림은 담당자와 관리자에게 함께 보낸다.
     * 담당자가 퇴사했으면 기록에 담당 변경·연장이 필요하다고 남긴다.
     */
    private fun notifyOwner(
        appId: Long,
        today: LocalDate,
    ) {
        transactionTemplate.executeWithoutResult {
            val state = lockAndFind(appId, today) ?: return@executeWithoutResult
            if (!state.inactive || state.notifiedOn != null) return@executeWithoutResult
            val app = app(appId)
            val respondUntil = maxOf(today.plusDays(RESPOND_DAYS), checkNotNull(state.detectedOn))
            val ownerRetired = app.owner.status != MemberStatus.ACTIVE
            lifecycleEventRecorder.record(
                LifecycleEvent(
                    app = app,
                    type = LifecycleEventType.OWNER_NOTIFIED,
                    // 수신자를 남긴다(0.3). 담당자가 퇴사했으면 알림은 관리자에게 간다. 관리자는 운영 관리 화면으로 보므로 함께 받지 않는다(S15P31A406-444).
                    detail =
                        if (ownerRetired) {
                            "수신: 관리자(담당자 퇴사, 담당 변경 또는 연장 필요)"
                        } else {
                            "수신: 담당자 ${app.owner.name}"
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
                    NotificationMessage.title("중단 예고", app.name),
                    "${app.name}을(를) 30일간 사용하지 않으면 ${respondUntil}에 앱 DB를 백업한 뒤 중단합니다.\n마지막 접속: $lastAccess\n" +
                        "계속 쓰려면 중단 예정일 전에 앱에 접속하거나 사용 기간을 연장하세요. " +
                        "중단 후 90일이 지나면 저장소·이미지·백업과 전용 리소스를 영구 삭제합니다.",
                    appId,
                ),
                NotificationRecipients(owners = listOf(app.owner)),
            )
        }
    }

    /**
     * 삭제 예고(9.3.8): 앱 행을 잠근 뒤 아직 예고 대상인지 다시 확인하고, `DISPOSE_NOTIFIED`와 알림을 한 트랜잭션으로 남긴다.
     * 삭제 7일 전부터 한 번만 보낸다(같은 날 다시 실행해도 기록이 있어 건너뜀). 담당자가 퇴사했으면 그 몫은 관리자에게 간다.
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
                    NotificationMessage.title("삭제 예고", app.name),
                    "${app.name}을(를) ${state.nextStageOn}에 영구 삭제합니다.\n" +
                        "저장소·이미지·백업과 전용 리소스를 삭제하면 복구할 수 없습니다.\n" +
                        "계속 쓰려면 삭제 예정일 전에 확인용 배포를 한 뒤 공개 요청을 올리세요. 코드를 고치지 않아도 됩니다. " +
                        "확인용 배포를 하면 삭제 예정일이 그날부터 90일 뒤로 미뤄집니다.",
                    appId,
                ),
                NotificationRecipients(owners = listOf(app.owner)),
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
            if (!state.autoStopTarget ||
                state.autoStopHalted ||
                lifecycleStateRepository.autoStopStartedOn(appId, today) ||
                lifecycleStateRepository.hasRecentAccess(appId, today)
            ) {
                return@executeWithoutResult
            }
            val result = operationStarter.start(appId, Operation.STOP, actorId = null, reason = AUTO_STOP_REASON)
            if (result !is StartResult.Started) log.info("정리 배치가 자동 중단을 시작하지 않았습니다. appId={}, result={}", appId, result)
        }
    }

    /**
     * 이전 비활성 앱 삭제(9.3.14): 백업 삭제일이 된 이전 비활성 앱을 중단 앱과 같은 삭제 작업([DisposeProcedure])으로 지운다.
     * 작업 시작 때 앱 행을 잠그고 아직 대상인지 다시 확인한다. 복구는 백업 삭제일 전날까지만 시작할 수 있어 지우는 동안 새 복구가 시작되지 않는다.
     */
    private fun purge(
        appId: Long,
        today: LocalDate,
    ) {
        operationStarter.start(appId, Operation.DISPOSE, actorId = null, reason = "복구 기한 만료") {
            lifecycleStateRepository.findByAppIds(listOf(appId), today).firstOrNull()?.purgeDue(today) == true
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

    /**
     * 자동 삭제(9.3.8)의 시작 기록을 남긴다. 진행 중이거나 상태가 바뀌었으면 시작하지 않는다.
     * 대상은 배치 시작 때 골랐으므로, 그사이 중단 중 확인용 배포로 삭제 예정일이 미뤄졌으면 앱 행을 잠근 뒤 다시 확인해 지우지 않는다.
     */
    private fun startDispose(
        state: LifecycleState,
        today: LocalDate,
    ) = each(state, "자동 ${Operation.DISPOSE.name}") {
        val result =
            operationStarter.start(state.appId, Operation.DISPOSE, actorId = null, reason = null) {
                lifecycleStateRepository.findByAppIds(listOf(state.appId), today).firstOrNull()?.nextStageReached(today) == true
            }
        if (result !is StartResult.Started) {
            log.info(
                "정리 배치가 작업을 시작하지 않았습니다. appId={}, operation={}, result={}",
                state.appId,
                Operation.DISPOSE,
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

    /** 다음 단계 예정일(중단이면 삭제 예정일)이 오늘이거나 지났다. */
    private fun LifecycleState.nextStageReached(today: LocalDate): Boolean = nextStageOn?.isAfter(today) == false

    private fun app(appId: Long): App = checkNotNull(entityManager.find(App::class.java, appId)) { "앱이 없습니다. appId=$appId" }

    private companion object {
        /** 중단 예고 뒤 중단까지의 최소 날 수(기능 명세서 9.3.2, 오늘 + 7일) */
        const val RESPOND_DAYS = 7L

        /** 정리 배치를 시작하는 시각(기능 명세서 0.5, KST) */
        val START_TIME: LocalTime = LocalTime.of(0, 30)

        /** 자동 중지 사유(9.3.7) */
        const val AUTO_STOP_REASON = "무응답"

        /** 폐기할 수 있는 상태. `ARCHIVED`는 2단계(ADR 0033) 전에 보관된 앱이다. */
        val DISPOSABLE = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
    }
}
