package kr.co.gscode.deployment.rollback

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ManifestCommit
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.manifest.isStatic
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 롤백(DEP-13)을 비동기로 진행합니다. 단계는 `app_rollback.step`에 남깁니다.
 *
 * 앱 DB를 쓰는 앱([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절 「롤백」):
 * 1. `RESERVE_SPACE`: 앱 DB 역할·접속 수단을 확인하고 복원할 DB 몫을 예약합니다(2차 차단). 모자라면 잠그지 않고 실패로 끝냅니다.
 * 2. `LOCK_WRITES`: 지금 공개 DB의 쓰기를 잠급니다(읽기는 계속).
 * 3. `RESTORE`: 예약한 DB를 만들고 그 버전이 쓰던 공개 DB 백업(S3)을 복원합니다.
 * 4. `DEPLOY`: 되돌릴 산출물로 새 release(`database: {복원 DB, env: prod}`)를 커밋하고 PreSync 마이그레이션 Job과 새 pod가 Healthy가 되기를 기다립니다.
 * 5. `SWITCH_ROUTE`: 복원 DB를 공개 DB로 바꾸고(지금 공개 DB는 `RETIRED`) 공개 주소를 새 release로 돌립니다. 이전 공개 release는 같은 커밋에서 지웁니다.
 * 6. `UNLOCK_WRITES`: 교체된 공개 DB에서 제한 계정을 닫고 쓰기 잠금을 푼 뒤 성공으로 끝냅니다. 교체된 공개 DB는 S3에 백업·검증한 뒤 지웁니다.
 *
 * 앱 DB가 없는 컨테이너 앱은 4·5단계만, 정적 앱은 5단계만 합니다(정적 파일은 산출물마다 남아 있음).
 *
 * 공개 주소를 바꾸기 전에 실패하거나 제한 시간([stepTimeout])을 넘으면 새 release를 지우고, 복원 DB를 지우고, 쓰기 잠금을 푼 뒤 실패로 끝냅니다.
 * 지금 공개 버전과 공개 DB는 그대로입니다. 배포 플랫폼이 다시 뜨면 주소를 바꾸기 전에 멈춘 롤백은 실패로 끝내고, 그 뒤면 남은 단계를 이어 갑니다.
 * 롤백 중에는 같은 앱의 배포 정의를 바꾸는 다른 요청을 받지 않으므로([RollbackGuard]) 이 작업만 release를 바꿉니다.
 */
@Service
class ReleaseRollbacker(
    private val appRepository: AppRepository,
    private val rollbackRepository: AppRollbackRepository,
    private val appDatabaseService: AppDatabaseService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val deployManifestService: DeployManifestService,
    private val accessCache: AccessCacheNotifications,
    private val transactionTemplate: TransactionTemplate,
) {
    private val active =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<Long>()
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor: ExecutorService =
        Executors.newFixedThreadPool(WORKERS) { Thread(it, "release-rollback").apply { isDaemon = true } }

    /** 새 release가 뜨기를 기다리는 최대 시간과 다시 확인하는 간격입니다. 앱 DB를 쓰는 release는 마이그레이션 Job까지 두 배를 기다립니다. 테스트에서 줄입니다. */
    var stepTimeout: Duration = STEP_TIMEOUT
    var pollInterval: Duration = POLL_INTERVAL
    var clock: Clock = Clock.systemUTC()

    /** 작업을 별도 스레드에서 돌립니다. 테스트는 작업을 모았다가 직접 실행하도록 바꿉니다. */
    var dispatch: (Runnable) -> Unit = { executor.execute(it) }

    @TransactionalEventListener(fallbackExecution = true)
    fun onStarted(event: RollbackStarted) {
        dispatch { runSafely(event.rollbackId) { rollback(event.rollbackId) } }
    }

    /** 1~6단계를 진행합니다. 테스트가 직접 부릅니다. */
    fun rollback(rollbackId: Long) {
        val target = load(rollbackId) ?: return
        if (target.step != RollbackStep.RESERVE_SPACE && target.step != RollbackStep.DEPLOY) return

        var database: ReleaseDatabase? = null
        if (target.restoresDatabase) {
            // 1. 복원할 DB 몫 예약
            val reserved =
                attempt(target, MESSAGE_RESERVE_FAILED) {
                    appDatabaseService.prepareApp(target.appId)
                    appDatabaseService.reserve(target.appId, AppDbEnv.PROD, deploymentId = target.deploymentId)
                } ?: return

            // 2. 지금 공개 DB 쓰기 잠금
            if (!move(target, RollbackStep.LOCK_WRITES)) return
            attempt(target, MESSAGE_LOCK_FAILED) { appDatabaseService.lockWrites(target.appId) } ?: return

            // 3. 그 버전이 쓰던 공개 DB 백업 복원
            if (!move(target, RollbackStep.RESTORE)) return
            attempt(target, MESSAGE_RESTORE_FAILED) { appDatabaseService.restoreBackup(reserved.id, checkNotNull(target.backupKey)) }
                ?: return
            log.info("롤백할 공개 DB를 복원했습니다. rollbackId={} database={} backupKey={}", rollbackId, reserved.name, target.backupKey)
            database = ReleaseDatabase(reserved.name, AppDbEnv.PROD.code)
            if (!move(target, RollbackStep.DEPLOY)) return
        }

        // 4. 되돌릴 산출물로 새 release를 띄웁니다. 정적 앱은 띄울 pod가 없어 주소만 바꿉니다.
        if (!target.app.type.isStatic) {
            val commit =
                attempt(target, MESSAGE_COMMIT_FAILED) {
                    Holder(deployManifestService.addRollbackRelease(target.app, target.deploymentId, target.imageName, database))
                } ?: return
            if (!awaitRollout(target, commit.value)) return
        }

        switchRoute(rollbackId)
    }

    /**
     * 5·6단계: 공개 주소를 바꾸고(앱 DB를 쓰면 쓰기 잠금을 푼 뒤) 성공으로 끝냅니다. 중단 복구가 `SWITCH_ROUTE`·`UNLOCK_WRITES`에서 다시 부릅니다.
     * 주소를 바꾸지 못하면(배포 정의 커밋 실패) 몇 번 다시 해 보고, 그래도 안 되면 아무것도 바뀌지 않은 것이므로 실패 처리로 끝냅니다.
     */
    fun switchRoute(rollbackId: Long) {
        val target = load(rollbackId) ?: return
        if (target.step.isBeforeSwitch || target.step == RollbackStep.SWITCH_ROUTE) {
            if (!move(target, RollbackStep.SWITCH_ROUTE)) return
            val switched = retry("공개 주소 전환", rollbackId) { switchInLock(rollbackId) }
            if (switched == null) {
                fail(rollbackId, MESSAGE_SWITCH_FAILED, force = true)
                return
            }
            if (!switched) return
        }
        if (!target.restoresDatabase) {
            log.info("롤백을 마쳤습니다. projectId={} rollbackId={} to={}", target.appId, rollbackId, target.imageName)
            return
        }

        // 6. 교체된 공개 DB를 닫고 쓰기 잠금을 풉니다. 풀지 못하면 진행 중으로 남겨, 다시 뜰 때 이어 갑니다.
        val retired =
            appDatabaseRepository.findLive(target.appId).filter {
                it.env == AppDbEnv.PROD &&
                    it.status == AppDatabaseStatus.RETIRED
            }
        val unlocked =
            retry("쓰기 잠금 해제", rollbackId) {
                retired.forEach { appDatabaseService.closeRetired(it.id) }
                appDatabaseService.unlockWrites(target.appId)
                true
            }
        if (unlocked == null) {
            log.error("공개 DB 쓰기 잠금을 풀지 못했습니다. 자동 복구 주기에 다시 시도합니다. rollbackId={}", rollbackId)
            return
        }
        transactionTemplate.executeWithoutResult { rollbackRepository.succeed(rollbackId) }
        log.info("롤백을 마쳤습니다. projectId={} rollbackId={} to={}", target.appId, rollbackId, target.imageName)
        retired.forEach(::dropRetiredQuietly)
    }

    /**
     * 배포 플랫폼이 다시 뜨면 진행 중인 롤백을 정리합니다. 공개 주소를 바꾸기 전에 멈췄으면 실패로 끝내고(새 release·복원 DB 삭제, 잠금 해제),
     * 바꾼 뒤면 남은 단계(잠금 해제·정리)를 이어 갑니다. 작업 스레드는 배포 플랫폼 pod마다 있으므로 복제 수 1을 전제로 합니다.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recover() {
        rollbackRepository.findIdsInProgress().forEach { id -> dispatch { runSafely(id) { resume(id) } } }
    }

    /** 주소 전환 뒤 잠금 해제가 실패한 작업은 서버 재시작 없이도 이어서 마무리한다. */
    fun retryPendingUnlocks() {
        rollbackRepository.findIdsInProgress().forEach { id ->
            if (load(id)?.step == RollbackStep.UNLOCK_WRITES) dispatch { runSafely(id) { switchRoute(id) } }
        }
    }

    fun resume(rollbackId: Long) {
        val target = load(rollbackId) ?: return
        log.warn("멈춘 롤백을 정리합니다. rollbackId={} step={}", rollbackId, target.step)
        if (target.step.isBeforeSwitch) fail(rollbackId, MESSAGE_INTERRUPTED) else switchRoute(rollbackId)
    }

    /** 앱·롤백 행을 잠그고 복원 DB를 공개 DB로 바꾼 뒤 공개 주소를 커밋합니다. 커밋이 마지막이라 실패하면 DB 쪽도 되돌려집니다. */
    private fun switchInLock(rollbackId: Long): Boolean =
        transactionTemplate.execute {
            val appId = rollbackRepository.find(rollbackId)?.appId ?: return@execute false
            val app = appRepository.findByIdForUpdate(appId) ?: return@execute false
            val rollback = rollbackRepository.findForUpdate(rollbackId) ?: return@execute false
            if (rollback.status != RollbackStatus.IN_PROGRESS) return@execute false
            if (rollback.restoresDatabase) {
                appDatabaseRepository
                    .findByDeployment(rollback.deploymentId, AppDbEnv.PROD)
                    ?.takeIf { it.status == AppDatabaseStatus.CREATING }
                    ?.let { appDatabaseService.activate(it.id) }
                rollbackRepository.move(rollbackId, RollbackStep.UNLOCK_WRITES)
            } else {
                rollbackRepository.succeed(rollbackId)
            }
            app.rollBackTo(rollback.imageName)
            deployManifestService.switchProdRelease(app, rollback.deploymentId, rollback.imageName)
            accessCache.appsChanged()
            true
        } == true

    /** 새 release의 마이그레이션 Job과 pod를 기다립니다. 실패하거나 시간을 넘으면 실패 처리로 끝내고 false입니다. */
    private fun awaitRollout(
        target: Target,
        commit: ManifestCommit?,
    ): Boolean {
        val startedAt = OffsetDateTime.now(clock)
        val deadline = Instant.now(clock).plus(if (target.restoresDatabase) stepTimeout.multipliedBy(2) else stepTimeout)
        while (true) {
            val rollout =
                try {
                    deployManifestService.promotionRollout(target.app, target.deploymentId, commit)
                } catch (e: BusinessException) {
                    log.warn("롤백 release 반영을 확인하지 못했습니다. 다시 확인합니다. rollbackId={} code={}", target.id, e.errorCode.code)
                    null
                }
            if (rollout?.healthy == true) return true
            val failure =
                if (rollout?.failed == true) {
                    MESSAGE_START_FAILED
                } else {
                    runCatching { deployManifestService.releaseStartupFailure(target.app, target.deploymentId, startedAt) }
                        .getOrNull()
                        ?.let { "$MESSAGE_START_FAILED\n\n$it" }
                }
            if (failure != null) {
                fail(target.id, failure)
                return false
            }
            if (!Instant.now(clock).isBefore(deadline)) {
                fail(target.id, MESSAGE_START_TIMEOUT)
                return false
            }
            Thread.sleep(pollInterval.toMillis())
        }
    }

    /**
     * 실패 처리: 새 release를 지우고, 복원 DB를 지우고, 쓰기 잠금을 푼 뒤 실패로 끝냅니다. 지금 공개 버전·공개 DB는 그대로입니다.
     * 공개 주소를 바꾼 뒤(`SWITCH_ROUTE` 이후)에는 되돌리지 않습니다. [force]는 주소 전환 커밋이 실패해 아무것도 바뀌지 않았을 때만 씁니다.
     */
    private fun fail(
        rollbackId: Long,
        error: String,
        force: Boolean = false,
    ) {
        val target = load(rollbackId) ?: return
        if (!target.step.isBeforeSwitch && !force) {
            log.error("공개 주소를 바꾼 뒤라 롤백을 되돌리지 않습니다. rollbackId={} step={}", rollbackId, target.step)
            return
        }
        log.warn("롤백이 실패해 되돌립니다. rollbackId={} step={}", rollbackId, target.step)
        quietly("롤백 release 지우기", rollbackId) { deployManifestService.removeRollbackRelease(target.app, target.deploymentId) }
        if (target.restoresDatabase) {
            appDatabaseRepository
                .findByDeployment(target.deploymentId, AppDbEnv.PROD)
                ?.takeIf { it.status == AppDatabaseStatus.CREATING }
                ?.let { quietly("복원 DB 지우기", rollbackId) { appDatabaseService.discard(it.id) } }
            if (appDatabaseRepository.findActive(target.appId, AppDbEnv.PROD) != null) {
                val unlocked = retry("쓰기 잠금 해제", rollbackId) { appDatabaseService.unlockWrites(target.appId) }
                if (unlocked == null) log.error("공개 DB 쓰기 잠금을 풀지 못했습니다. 자동 복구 주기에 다시 시도하며 관리자에게 알립니다. projectId={}", target.appId)
            }
        }
        transactionTemplate.executeWithoutResult { rollbackRepository.fail(rollbackId, error.take(MAX_ERROR_LENGTH)) }
    }

    /** 진행 중인 롤백을 읽습니다. 끝났으면 null입니다. */
    private fun load(rollbackId: Long): Target? {
        val rollback = rollbackRepository.find(rollbackId)?.takeIf { it.status == RollbackStatus.IN_PROGRESS } ?: return null
        val app = appRepository.findById(rollback.appId).orElse(null) ?: return null
        return Target(rollback, app)
    }

    /** 다음 단계로 넘어갑니다. 그사이 롤백이 끝났으면 false입니다. */
    private fun move(
        target: Target,
        step: RollbackStep,
    ): Boolean = transactionTemplate.execute { rollbackRepository.move(target.id, step) } == true

    /** 지금 단계의 일을 합니다. 실패하면 그 단계에서 실패 처리로 끝내고 null입니다. */
    private fun <T : Any> attempt(
        target: Target,
        message: String,
        block: () -> T,
    ): T? =
        try {
            block()
        } catch (e: Exception) {
            log.error("롤백 단계가 실패했습니다. rollbackId={}", target.id, e)
            fail(target.id, messageOf(e, message))
            null
        }

    /** 배포 정의·DB가 잠깐 안 될 때를 위해 몇 번 다시 해 봅니다. 끝내 안 되면 null입니다. */
    private fun <T : Any> retry(
        what: String,
        rollbackId: Long,
        block: () -> T,
    ): T? {
        repeat(RETRIES) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                log.warn("{}에 실패했습니다. rollbackId={} attempt={}", what, rollbackId, attempt + 1, e)
                if (attempt + 1 < RETRIES) Thread.sleep(pollInterval.toMillis())
            }
        }
        return null
    }

    private fun quietly(
        what: String,
        rollbackId: Long,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.error("{}에 실패했습니다. rollbackId={}", what, rollbackId, e)
        }
    }

    private fun dropRetiredQuietly(database: AppDatabase) {
        try {
            appDatabaseService.dropRetired(database.id)
        } catch (e: Exception) {
            log.error("교체된 앱 DB를 지우지 못했습니다. 다음 정리에서 다시 지웁니다. database={}", database.name, e)
        }
    }

    private fun runSafely(
        rollbackId: Long,
        block: () -> Unit,
    ) {
        if (!active.add(rollbackId)) return
        try {
            block()
        } catch (e: Exception) {
            log.error("롤백이 예기치 않게 실패했습니다. rollbackId={}", rollbackId, e)
            runCatching { fail(rollbackId, MESSAGE_UNEXPECTED) }
        } finally {
            active.remove(rollbackId)
        }
    }

    @PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    private class Target(
        val rollback: AppRollback,
        val app: App,
    ) {
        val id: Long get() = rollback.id
        val appId: Long get() = rollback.appId
        val step: RollbackStep get() = rollback.step
        val deploymentId: String get() = rollback.deploymentId
        val imageName: String get() = rollback.imageName
        val backupKey: String? get() = rollback.backupKey
        val restoresDatabase: Boolean get() = rollback.restoresDatabase
    }

    /** null도 담아 결과로 돌려주기 위한 상자입니다. */
    private data class Holder<T>(
        val value: T?,
    )

    companion object {
        private const val WORKERS = 2
        private const val RETRIES = 3
        private const val MAX_ERROR_LENGTH = 16_000
        val STEP_TIMEOUT: Duration = Duration.ofMinutes(10)
        val POLL_INTERVAL: Duration = Duration.ofSeconds(5)

        private const val KEEP = "지금 공개 버전과 공개 DB는 그대로입니다."
        private const val RETRY_PLATFORM = "앱 코드 문제가 아닙니다. 다시 되돌려 보고, 계속 실패하면 관리자에게 문의해 주세요."

        const val MESSAGE_RESERVE_FAILED = "되돌릴 공개 DB 자리를 준비하지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_LOCK_FAILED = "지금 공개 DB의 쓰기를 잠그지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_RESTORE_FAILED = "그 버전이 쓰던 공개 DB 백업을 복원하지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_COMMIT_FAILED = "되돌릴 버전을 배포 정의에 넣지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_START_FAILED = "되돌릴 버전이 뜨지 못했습니다. $KEEP 이미지가 저장소에서 지워졌거나 지금 환경 변수로 뜨지 못하는지 확인해 주세요."
        const val MESSAGE_START_TIMEOUT =
            "되돌릴 버전이 제한 시간 안에 뜨지 못했습니다. $KEEP 이미지가 저장소에서 지워졌거나 지금 환경 변수로 뜨지 못하는지 확인해 주세요."
        const val MESSAGE_SWITCH_FAILED = "공개 주소를 바꾸지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_INTERRUPTED = "배포 플랫폼이 다시 시작돼 롤백을 마치지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_UNEXPECTED = "롤백 중 배포 플랫폼에서 알 수 없는 오류가 났습니다. $KEEP $RETRY_PLATFORM"

        /** 앱 DB 공간 부족(ERR-ADB-01)은 그 문구를 그대로 씁니다. */
        fun messageOf(
            error: Throwable,
            fallback: String,
        ): String {
            if (error is BusinessException && error.errorCode == ErrorCode.APP_DB_SPACE_EXHAUSTED) {
                return "${error.errorCode.message} (${error.errorCode.code}) $KEEP"
            }
            return fallback
        }
    }
}
