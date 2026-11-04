package kr.co.gscode.deployment.deploy.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppLifecycleService
import kr.co.gscode.deployment.argocd.JobContainerState
import kr.co.gscode.deployment.deploy.domain.BuildLogMasker
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ManifestCommit
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.DevelopDeployDbStep
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 앱 DB를 켠 앱의 확인용 배포에서 테스트 DB를 준비하고 바꿉니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 3·6·14절).
 * HOOK-01이 빌드 성공을 기록하고 바로 응답하면, 웹훅 트랜잭션이 커밋된 뒤 이 서비스가 별도 스레드에서 차례로 진행합니다.
 *
 * 1. `PREPARE_APP`: 처음이면 `app.yaml`의 `appDatabase: true`를 커밋하고 `<앱>-routing`이 Synced·Healthy가 될 때까지 기다린 뒤,
 *    DB 역할과 pod 접속 수단(운영 Pod Identity 연결, 로컬 Secret)을 만듭니다([AppDatabaseService.prepareApp], 「커밋 순서」 1~3).
 * 2. `CREATE_DATABASE`: 용량을 예약하고(2차 차단) 테스트 DB를 만듭니다. 공개 DB가 있으면 잠그지 않고 그 최신본을 복제하고, 없으면 빈 DB입니다.
 *    중지된(`STOPPED`) 앱은 공개 이력과 상관없이 중단 백업에서 데이터를 가져옵니다([AppLifecycleService.restoreStoppedForDevDeploy], S15P31A406-399·504).
 *    공개 DB가 있으면 먼저 되살린 뒤 복제하고, 없으면 테스트 DB를 중단 백업으로 만듭니다.
 * 3. `MIGRATE`: release에 `database: {name, env: dev}`를 적어 커밋합니다(「커밋 순서」 4). Argo CD가 PreSync 마이그레이션 Job을 돌립니다.
 * 4. `ACTIVATE`: 반영이 성공하면 마이그레이션 걸린 시간을 남기고 새 테스트 DB를 쓰는 것으로 바꾼 뒤(activate) 이전 테스트 DB를 지웁니다.
 *    반영이 실패하면 마이그레이션 로그 끝부분을 실패 사유로 남기고, 배포 정의를 이전 확인용 release로 되돌린 뒤(없으면 이번 release만 지움) 새 테스트 DB를 지웁니다(discard).
 *
 * 단계와 실패 사유는 앱의 `develop_deploy_db_step`·`develop_deploy_error`에 남아 DEP-06·09가 보여 줍니다. 단계마다 앱 행을 잠가
 * 그사이 새 배포가 시작됐거나(최근 배포가 아님) 공개 심사·정리가 시작됐으면 멈추고 만든 테스트 DB를 지웁니다.
 * 같은 앱의 확인용 배포는 Jenkins가 하나씩 실행하므로 이 작업도 앱마다 하나씩 돕니다.
 */
@Service
class DevAppDatabaseDeployer(
    private val appRepository: AppRepository,
    private val appDatabaseService: AppDatabaseService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val deployManifestService: DeployManifestService,
    private val devDeployStatusService: DevDeployStatusService,
    private val publishRequestRepository: PublishRequestRepository,
    private val appCleanupGuard: AppCleanupGuard,
    private val appLifecycleService: AppLifecycleService,
    private val transactionTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor: ExecutorService =
        Executors.newFixedThreadPool(WORKERS) { Thread(it, "dev-deploy-app-db").apply { isDaemon = true } }

    /** 라우팅 Application이 ServiceAccount를 만들 때까지 기다리는 최대 시간과 다시 확인하는 간격입니다. 테스트에서 줄입니다. */
    var routingTimeout: Duration = ROUTING_TIMEOUT
    var routingPollInterval: Duration = ROUTING_POLL_INTERVAL
    var clock: Clock = Clock.systemUTC()

    /** 작업을 별도 스레드에서 돌립니다. 테스트는 작업을 모았다가 직접 실행하도록 바꿉니다. */
    var dispatch: (Runnable) -> Unit = { executor.execute(it) }

    @TransactionalEventListener(fallbackExecution = true)
    fun onRequested(event: AppDatabaseDevDeployRequested) {
        dispatch {
            runSafely(
                event.projectId,
                event.deploymentId,
            ) { prepareAndCommit(event.projectId, event.deploymentId, event.imageName) }
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    fun onReflected(event: AppDatabaseDevDeployReflected) {
        dispatch { runSafely(event.projectId, event.deploymentId) { finish(event.projectId, event.deploymentId, event.succeeded) } }
    }

    /**
     * 1~3단계: 테스트 DB를 준비하고 release를 커밋합니다. 테스트가 직접 부릅니다.
     * 실패하면 그 단계에서 확인용 배포를 실패로 끝내고 사유를 남깁니다. 지금 확인용 pod와 테스트 DB는 그대로입니다.
     */
    fun prepareAndCommit(
        projectId: Long,
        deploymentId: DeploymentId,
        imageName: String,
    ) {
        // 1. 앱 DB 준비
        val enabledCommit =
            inLock(projectId, deploymentId) { app ->
                app.moveDevelopDeployDbStep(deploymentId.value, DevelopDeployDbStep.PREPARE_APP)
                try {
                    Holder(deployManifestService.enableAppDatabase(app))
                } catch (e: RuntimeException) {
                    log.error("app.yaml에 앱 DB를 켜지 못했습니다. projectId={} deploymentId={}", projectId, deploymentId, e)
                    app.failDevelopDeploy(deploymentId.value, messageOf(DevelopDeployDbStep.PREPARE_APP, e))
                    null
                }
            } ?: return
        val commit = enabledCommit.value
        if (commit != null && !awaitRouting(projectId, deploymentId, commit)) return
        attemptOutside(projectId, deploymentId, DevelopDeployDbStep.PREPARE_APP) { appDatabaseService.prepareApp(projectId) } ?: return

        // 2. 테스트 DB 만들기(예약 → 만들기 → 공개 DB가 있으면 복제)
        inLock(projectId, deploymentId) { app -> app.moveDevelopDeployDbStep(deploymentId.value, DevelopDeployDbStep.CREATE_DATABASE) }
            ?: return
        // 중지된 앱은 공개 이력과 상관없이 중지 전 데이터를 중단 백업에서 가져옵니다(S15P31A406-399, S15P31A406-504).
        // 공개 DB가 있으면 먼저 되살려 테스트 DB가 복제하게 하고, 없으면 테스트 DB를 중단 백업으로 만듭니다.
        val stopped =
            attemptOutside(projectId, deploymentId, DevelopDeployDbStep.CREATE_DATABASE) {
                appLifecycleService.restoreStoppedForDevDeploy(projectId)
            } ?: return
        val database =
            attemptOutside(projectId, deploymentId, DevelopDeployDbStep.CREATE_DATABASE) {
                appDatabaseService.createTestDatabase(projectId, deploymentId.value, stopped.backupKey)
            } ?: return
        log.info("테스트 DB를 만들었습니다. projectId={} deploymentId={} database={}", projectId, deploymentId, database.name)

        // 3. release 커밋(database: {name, env: dev}). 그사이 새 배포·공개 심사·정리가 시작됐으면 만든 DB를 지웁니다.
        val committed =
            transactionTemplate.execute {
                val app = appRepository.findByIdForUpdate(projectId) ?: return@execute false
                if (!isCurrent(app, deploymentId) || isBlocked(app)) {
                    log.info("확인용 배포가 바뀌었거나 막혀 테스트 DB를 버립니다. projectId={} deploymentId={}", projectId, deploymentId)
                    if (isCurrent(app, deploymentId)) app.advanceDevelopDeploy(deploymentId.value, DevelopDeployStatus.SUCCEEDED)
                    return@execute false
                }
                app.moveDevelopDeployDbStep(deploymentId.value, DevelopDeployDbStep.MIGRATE)
                val ok =
                    devDeployStatusService.commitDevRelease(
                        app,
                        deploymentId,
                        imageName,
                        ReleaseDatabase(database.name, AppDbEnv.DEV.code),
                    )
                if (!ok) app.recordDevelopDeployError(deploymentId.value, MESSAGE_COMMIT_FAILED)
                ok
            } == true
        if (!committed) {
            discardQuietly(database)
            return
        }
        discardStale(projectId, deploymentId)
    }

    /**
     * 4단계: 반영이 끝난 뒤 테스트 DB를 바꾸거나 버립니다. 다시 불러도 결과가 같습니다(이미 바꾼·버린 DB는 넘김). 테스트가 직접 부릅니다.
     * 성공하면 마이그레이션 걸린 시간(Flyway 컨테이너 시작~종료)을 남깁니다. 30초를 넘으면 DEP-06·공개 요청 화면이 경고합니다(14절).
     */
    fun finish(
        projectId: Long,
        deploymentId: DeploymentId,
        succeeded: Boolean,
    ) {
        val database = appDatabaseRepository.findByDeployment(deploymentId.value, AppDbEnv.DEV) ?: return
        if (database.status != AppDatabaseStatus.CREATING) return
        val app = appRepository.findById(projectId).orElse(null) ?: return
        val job = deployManifestService.migrationJob(app, deploymentId)
        job?.duration?.let {
            appDatabaseService.recordMigrationDuration(
                database.id,
                it.toMillis().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
        }

        if (succeeded) {
            transactionTemplate.executeWithoutResult {
                appRepository
                    .findByIdForUpdate(
                        projectId,
                    )?.moveDevelopDeployDbStep(deploymentId.value, DevelopDeployDbStep.ACTIVATE, force = true)
            }
            val previous = appDatabaseService.activate(database.id)
            log.info("새 테스트 DB를 씁니다. projectId={} database={} previous={}", projectId, database.name, previous?.name)
            previous?.let { dropRetiredQuietly(it) }
            return
        }

        // 배포 정의를 되돌리면 release Application과 마이그레이션 Job이 지워지므로, 로그를 먼저 읽습니다.
        val migrated = job?.isSucceeded == true
        val error = if (migrated) MESSAGE_ACTIVATE_FAILED else migrationFailure(app, deploymentId, job)
        rollbackRelease(projectId, deploymentId)
        discardQuietly(database)
        transactionTemplate.executeWithoutResult {
            val locked = appRepository.findByIdForUpdate(projectId) ?: return@executeWithoutResult
            if (migrated) locked.moveDevelopDeployDbStep(deploymentId.value, DevelopDeployDbStep.ACTIVATE, force = true)
            locked.recordDevelopDeployError(deploymentId.value, error)
        }
        log.warn("확인용 배포가 실패해 새 테스트 DB를 지웠습니다. projectId={} deploymentId={} migrated={}", projectId, deploymentId, migrated)
    }

    /**
     * 배포 플랫폼이 다시 뜨면, 테스트 DB를 준비하던 배포는 이어 갈 수 없으므로(이미지·진행 상황을 메모리에 둠) 실패로 끝내고 만든 DB를 지웁니다.
     * 반영이 끝났는데 테스트 DB를 바꾸지 못한 배포는 [finish]를 다시 부릅니다.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recover() {
        if (!appDatabaseService.isEnabled) return
        appRepository.findIdsWithDevelopDeployDbStep(AppStatus.DISPOSED).forEach { projectId ->
            dispatch {
                runCatching { recoverApp(projectId) }.onFailure { log.error("테스트 DB 단계를 정리하지 못했습니다. projectId={}", projectId, it) }
            }
        }
    }

    private fun recoverApp(projectId: Long) {
        val state =
            transactionTemplate.execute {
                val app = appRepository.findByIdForUpdate(projectId) ?: return@execute null
                val deploymentId = app.developDeploymentId?.let(DeploymentId::parse) ?: return@execute null
                if (app.developDeployStatus == DevelopDeployStatus.DEPLOYING && app.developDeployDbStep in PREPARING) {
                    app.failDevelopDeploy(deploymentId.value, MESSAGE_INTERRUPTED)
                }
                Triple(deploymentId, app.developDeployStatus, app.developDeployDbStep)
            } ?: return
        val (deploymentId, status, step) = state
        when {
            step in PREPARING -> appDatabaseRepository.findByDeployment(deploymentId.value, AppDbEnv.DEV)?.let(::discardQuietly)
            status == DevelopDeployStatus.SUCCEEDED || status == DevelopDeployStatus.FAILED ->
                finish(projectId, deploymentId, status == DevelopDeployStatus.SUCCEEDED)
        }
    }

    /** 라우팅 Application이 Synced·Healthy가 될 때까지 기다립니다. 시간 안에 안 되면 실패로 끝내고 false입니다. */
    private fun awaitRouting(
        projectId: Long,
        deploymentId: DeploymentId,
        commit: ManifestCommit,
    ): Boolean {
        val deadline = Instant.now(clock).plus(routingTimeout)
        while (true) {
            val app = appRepository.findById(projectId).orElse(null) ?: return false
            if (!isCurrent(app, deploymentId)) return false
            val ready =
                try {
                    deployManifestService.isRoutingReady(app, commit)
                } catch (e: BusinessException) {
                    log.warn("라우팅 반영을 확인하지 못했습니다. 다시 확인합니다. projectId={} code={}", projectId, e.errorCode.code)
                    false
                }
            if (ready) return true
            if (!Instant.now(clock).isBefore(deadline)) {
                fail(projectId, deploymentId, MESSAGE_ROUTING_TIMEOUT)
                return false
            }
            Thread.sleep(routingPollInterval.toMillis())
        }
    }

    /** 앱 행을 잠그고, 아직 이 배포가 최근 배포이고 반영 중일 때만 [block]을 실행합니다. 아니면 null입니다. */
    private fun <T : Any> inLock(
        projectId: Long,
        deploymentId: DeploymentId,
        block: (App) -> T?,
    ): T? =
        transactionTemplate.execute {
            val app = appRepository.findByIdForUpdate(projectId) ?: return@execute null
            if (!isCurrent(app, deploymentId)) return@execute null
            block(app)
        }

    /** 잠그지 않고(DB 만들기·복제처럼 오래 걸리는 일) [block]을 실행합니다. 실패하면 그 단계의 사유로 배포를 실패로 끝내고 null입니다. */
    private fun <T : Any> attemptOutside(
        projectId: Long,
        deploymentId: DeploymentId,
        step: DevelopDeployDbStep,
        block: () -> T,
    ): T? =
        try {
            block()
        } catch (e: RuntimeException) {
            log.error("테스트 DB 단계가 실패했습니다. projectId={} deploymentId={} step={}", projectId, deploymentId, step, e)
            fail(projectId, deploymentId, messageOf(step, e))
            null
        }

    private fun fail(
        projectId: Long,
        deploymentId: DeploymentId,
        error: String,
    ) {
        transactionTemplate.executeWithoutResult {
            appRepository
                .findByIdForUpdate(
                    projectId,
                )?.failDevelopDeploy(deploymentId.value, error)
        }
    }

    /** 이 배포보다 먼저 만들다 남은 테스트 DB(새 배포로 바뀌어 반영 결과를 받지 못한 배포)를 지워 예약을 돌려줍니다. */
    private fun discardStale(
        projectId: Long,
        deploymentId: DeploymentId,
    ) {
        appDatabaseRepository
            .findLive(projectId)
            .filter { it.env == AppDbEnv.DEV && it.status == AppDatabaseStatus.CREATING && it.deploymentId != deploymentId.value }
            .forEach(::discardQuietly)
    }

    /**
     * 실패한 release를 배포 정의에서 빼고 개발 주소를 이전 확인용 release로 되돌립니다. 이전이 없으면 개발 주소를 비웁니다([DeployManifestService.rollbackDevRelease]).
     * 지울 테스트 DB를 향해 마이그레이션 Job이 다시 뜨지 않게 하고, 확인용 주소가 살아 있는 release를 가리키게 합니다(S15P31A406-390).
     * 앱 행을 잠그고 커밋하며, 개발 배포 이미지도 되돌린 release의 산출물로 바꿉니다. 되돌리지 못해도 테스트 DB는 지우고, 다음 확인용 배포가 배포 정의를 바꿉니다.
     */
    private fun rollbackRelease(
        projectId: Long,
        deploymentId: DeploymentId,
    ) {
        try {
            transactionTemplate.executeWithoutResult {
                val app = appRepository.findByIdForUpdate(projectId) ?: return@executeWithoutResult
                val rollback = deployManifestService.rollbackDevRelease(app, deploymentId) ?: return@executeWithoutResult
                app.developImageName = rollback.reference
            }
        } catch (e: RuntimeException) {
            log.error("실패한 확인용 배포의 배포 정의를 되돌리지 못했습니다. projectId={} deploymentId={}", projectId, deploymentId, e)
        }
    }

    private fun discardQuietly(database: AppDatabase) {
        if (database.status != AppDatabaseStatus.CREATING) return
        try {
            appDatabaseService.discard(database.id)
        } catch (e: RuntimeException) {
            log.error("테스트 DB를 지우지 못했습니다. 다시 배포하면 다시 지웁니다. database={}", database.name, e)
        }
    }

    private fun dropRetiredQuietly(database: AppDatabase) {
        try {
            appDatabaseService.dropRetired(database.id)
        } catch (e: RuntimeException) {
            log.error("이전 테스트 DB를 지우지 못했습니다. 다음 정리에서 다시 지웁니다. database={}", database.name, e)
        }
    }

    private fun migrationFailure(
        app: App,
        deploymentId: DeploymentId,
        job: JobContainerState?,
    ): String {
        if (job == null) return MESSAGE_MIGRATION_NOT_FINISHED
        // 제한 시간을 넘긴 Job은 Argo CD가 다시 띄운 것일 수 있어 아직 도는 컨테이너의 로그도 읽습니다(웹 서버가 떠 끝나지 않는 경우 등).
        val log = deployManifestService.migrationLog(app, deploymentId, job, LOG_TAIL_LINES)?.takeIf { it.isNotBlank() }
        return buildString {
            append(if (job.isFinished) MESSAGE_MIGRATION_FAILED.format(job.exitCode) else MESSAGE_MIGRATION_TIMEOUT)
            if (log == null) {
                append("\n\n마이그레이션 로그를 읽지 못했습니다. 로컬에서 같은 마이그레이션을 실행해 확인해 주세요.")
            } else {
                append("\n\n--- 마이그레이션 로그(끝 ").append(LOG_TAIL_LINES).append("줄) ---\n")
                append(BuildLogMasker.mask(log).takeLast(MAX_ERROR_LENGTH))
            }
        }
    }

    private fun isCurrent(
        app: App,
        deploymentId: DeploymentId,
    ): Boolean = app.developDeploymentId == deploymentId.value && app.developDeployStatus == DevelopDeployStatus.DEPLOYING

    /** 공개 심사 중이거나 운영 관리 정리 작업이 진행 중이면 확인용 pod를 바꾸지 않습니다([DevDeployStatusService.applyBuildResult]와 같음). */
    private fun isBlocked(app: App): Boolean =
        publishRequestRepository.existsByAppIdAndStatusIn(checkNotNull(app.id), PublishRequestStatus.IN_REVIEW) ||
            appCleanupGuard.isInCleanup(app)

    private fun runSafely(
        projectId: Long,
        deploymentId: DeploymentId,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.error("테스트 DB 작업이 예기치 않게 실패했습니다. projectId={} deploymentId={}", projectId, deploymentId, e)
            runCatching { fail(projectId, deploymentId, MESSAGE_UNEXPECTED) }
        }
    }

    @PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    /** null도 담아 잠금 안 결과로 돌려주기 위한 상자입니다. */
    private data class Holder<T>(
        val value: T?,
    )

    companion object {
        private const val WORKERS = 2
        val ROUTING_TIMEOUT: Duration = Duration.ofMinutes(5)
        val ROUTING_POLL_INTERVAL: Duration = Duration.ofSeconds(5)
        const val LOG_TAIL_LINES = 100
        private const val MAX_ERROR_LENGTH = 16_000

        private val PREPARING = setOf(DevelopDeployDbStep.PREPARE_APP, DevelopDeployDbStep.CREATE_DATABASE)

        const val MESSAGE_PREPARE_FAILED =
            "앱 DB 접속 준비(DB 계정·접속 권한)에 실패했습니다. 앱 코드 문제가 아닙니다. 잠시 뒤 확인용 배포를 다시 요청하고, 계속 실패하면 관리자에게 문의해 주세요."
        const val MESSAGE_ROUTING_TIMEOUT =
            "앱 DB용 계정(ServiceAccount)이 제한 시간 안에 준비되지 않았습니다. 앱 코드 문제가 아닙니다. 잠시 뒤 확인용 배포를 다시 요청해 주세요."
        const val MESSAGE_CREATE_FAILED =
            "테스트 DB를 만들거나 공개 데이터를 복제하지 못했습니다. 앱 코드 문제가 아닙니다. 잠시 뒤 확인용 배포를 다시 요청하고, 계속 실패하면 관리자에게 문의해 주세요."
        const val MESSAGE_COMMIT_FAILED =
            "테스트 DB는 만들었지만 배포 정의에 넣지 못했습니다. 앱 코드 문제가 아닙니다. 잠시 뒤 확인용 배포를 다시 요청해 주세요."
        const val MESSAGE_MIGRATION_FAILED =
            "마이그레이션(Flyway)이 테스트 DB에서 실패했습니다(종료 코드 %s). 확인용 pod는 바뀌지 않았습니다. " +
                "아래 로그를 보고 src/main/resources/db/migration의 SQL을 고친 뒤 다시 배포해 주세요."
        const val MESSAGE_MIGRATION_NOT_FINISHED =
            "마이그레이션이 제한 시간 안에 끝나지 않았거나 시작하지 못했습니다. 마이그레이션이 너무 오래 걸리지 않는지, 앱 DB 설정이 맞는지 확인한 뒤 다시 배포해 주세요."
        const val MESSAGE_MIGRATION_TIMEOUT =
            "마이그레이션이 제한 시간(600초) 안에 끝나지 않았습니다. 확인용 pod는 바뀌지 않았습니다. " +
                "마이그레이션 전용 실행(GSCODE_DB_MIGRATE_ONLY=true)에서 웹 서버가 뜨지 않는지, 오래 걸리는 SQL이 없는지 아래 로그로 확인한 뒤 다시 배포해 주세요."
        const val MESSAGE_ACTIVATE_FAILED =
            "마이그레이션은 끝났지만 새 버전이 테스트 DB로 뜨지 못했습니다. 앱 로그(get_app_logs)에서 기동 오류를 확인해 주세요."
        const val MESSAGE_INTERRUPTED =
            "배포 플랫폼이 다시 시작돼 테스트 DB 준비를 마치지 못했습니다. 앱 코드 문제가 아닙니다. 확인용 배포를 다시 요청해 주세요."
        const val MESSAGE_UNEXPECTED =
            "테스트 DB를 준비하다 배포 플랫폼에서 알 수 없는 오류가 났습니다. 앱 코드 문제가 아닙니다. 잠시 뒤 다시 요청하고, 계속 실패하면 관리자에게 문의해 주세요."

        /** 단계별 실패 사유입니다. 앱 DB 공간 부족(ERR-ADB-01)은 그 문구를 그대로 씁니다. */
        fun messageOf(
            step: DevelopDeployDbStep,
            error: Throwable,
        ): String {
            if (error is BusinessException && error.errorCode == ErrorCode.APP_DB_SPACE_EXHAUSTED) {
                return "${ErrorCode.APP_DB_SPACE_EXHAUSTED.message} (${ErrorCode.APP_DB_SPACE_EXHAUSTED.code}) 지금 확인용 pod와 테스트 DB는 그대로입니다."
            }
            return when (step) {
                DevelopDeployDbStep.PREPARE_APP -> MESSAGE_PREPARE_FAILED
                DevelopDeployDbStep.CREATE_DATABASE -> MESSAGE_CREATE_FAILED
                DevelopDeployDbStep.MIGRATE -> MESSAGE_COMMIT_FAILED
                DevelopDeployDbStep.ACTIVATE -> MESSAGE_ACTIVATE_FAILED
            }
        }
    }
}
