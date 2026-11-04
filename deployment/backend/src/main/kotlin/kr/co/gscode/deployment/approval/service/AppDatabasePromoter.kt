package kr.co.gscode.deployment.approval.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.argocd.JobContainerState
import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.deploy.domain.BuildLogMasker
import kr.co.gscode.deployment.deploy.service.DevAppDatabaseSettings
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ManifestCommit
import kr.co.gscode.deployment.manifest.ReleaseDatabase
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.notification.service.ReviewResultNotifier
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PromotionStep
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.releasetag.ReleaseApproved
import kr.co.gscode.deployment.shareddata.SharedDataService
import org.hibernate.Hibernate
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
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

/** 앱 DB 공개 승인 전환을 시작했습니다. 승인 트랜잭션이 커밋된 뒤 [AppDatabasePromoter]가 별도 스레드에서 진행합니다. */
data class AppDatabasePromotionStarted(
    val publishRequestId: Long,
)

/**
 * 앱 DB를 쓰는 앱의 공개 승인(APR-03)을 비동기로 전환합니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 5·6·13절).
 * 승인은 요청을 PROMOTING으로 두고 202로 답하며, 트랜잭션이 커밋된 뒤 이 서비스가 단계를 차례로 진행합니다. 단계는 `publish_request.promotion_step`에 남깁니다.
 *
 * 1. `RESERVE_SPACE`: 앱 DB 역할·접속 수단을 확인하고 새 공개 DB 몫을 예약합니다(2차 차단). 모자라면 잠그지 않고 실패로 끝냅니다.
 *    요청에 공용 데이터(ADR 0041)가 있으면 공개 제한 계정에 그 권한을 먼저 줍니다. 새 pod가 뜰 때 접속할 수 있어야 하기 때문입니다.
 * 2. `LOCK_WRITES`: 이전 공개 DB가 있으면 쓰기를 잠급니다(읽기는 계속).
 * 3. `CLONE`: 새 공개 DB를 만들고 이전 공개 DB를 `pg_dump | pg_restore`로 복제합니다(첫 공개면 빈 DB).
 * 4. `MIGRATE`: 심사한 release의 `database`를 새 공개 DB(`env: prod`)로, 공용 데이터를 쓰면 `sharedData`도 함께 커밋합니다.
 *    Argo CD가 PreSync 마이그레이션 Job을 돌립니다.
 * 5. `RESTART`: 마이그레이션이 끝나면 같은 이미지 pod가 공개 계정으로 다시 떠 Healthy가 되기를 기다립니다.
 * 6. `SWITCH_ROUTE`: 새 공개 DB를 쓰는 것으로 바꾸고(이전 공개 DB는 `RETIRED`) 공개 주소를 그 release로 돌립니다. 앱은 운영 중이 됩니다.
 * 7. `UNLOCK_WRITES`: 이전 공개 DB에서 제한 계정을 닫고 쓰기 잠금을 푼 뒤 승인(APPROVED)으로 끝내고 알립니다.
 *    커밋되면 승인한 산출물에 ECR `release-{공개 요청 ID}` 태그를 붙입니다([ReleaseApproved], S15P31A406-445).
 *    이전 공개 DB는 S3에 백업·검증한 뒤 지우고, 심사에 쓴 테스트 DB도 지웁니다. 지우지 못하면 다음 정리에서 다시 지웁니다.
 *
 * 1~5단계에서 실패하거나 제한 시간([stepTimeout])을 넘으면 release를 테스트 DB로 되돌리고, 새 복제본을 지우고, 쓰기 잠금을 푼 뒤
 * PROMOTION_FAILED(승인되었으나 전환 실패로 거부됨)로 끝내고 요청자·담당자·승인자에게 알립니다. 공개 pod·공개 DB와 확인용 pod·테스트 DB는 그대로입니다.
 * 먼저 준 공용 데이터 권한도 승인 전 상태로 되돌립니다.
 * 배포 플랫폼이 다시 뜨면 `SWITCH_ROUTE` 전에 멈춘 전환은 실패로 끝내고, 그 뒤면 남은 단계를 이어 갑니다.
 * 전환 중에는 확인용 배포·새 공개 요청·환경 변수 쓰기·운영 관리 중지를 받지 않으므로 같은 앱의 release를 이 작업만 바꿉니다.
 */
@Service
class AppDatabasePromoter(
    private val appRepository: AppRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val appDatabaseService: AppDatabaseService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val deployManifestService: DeployManifestService,
    private val reviewResultNotifier: ReviewResultNotifier,
    private val accessCache: AccessCacheNotifications,
    private val eventPublisher: ApplicationEventPublisher,
    private val transactionTemplate: TransactionTemplate,
    private val sharedDataService: SharedDataService,
    private val dataLakeService: DataLakeService,
    private val approvalPublisher: ApprovalPublisher,
) {
    private val active =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<Long>()
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor: ExecutorService =
        Executors.newFixedThreadPool(WORKERS) { Thread(it, "publish-promotion").apply { isDaemon = true } }

    /** 마이그레이션·재시작 단계마다 기다리는 최대 시간과 다시 확인하는 간격입니다. 테스트에서 줄입니다. */
    var stepTimeout: Duration = STEP_TIMEOUT
    var pollInterval: Duration = POLL_INTERVAL
    var clock: Clock = Clock.systemUTC()

    /** 작업을 별도 스레드에서 돌립니다. 테스트는 작업을 모았다가 직접 실행하도록 바꿉니다. */
    var dispatch: (Runnable) -> Unit = { executor.execute(it) }

    /** DB 선택을 제거해 테스트 DB를 그대로 공개하는 우회 경로를 막는다. */
    fun validateSelection(request: PublishRequest) {
        if (!appDatabaseService.isEnabled ||
            request.app.type != AppType.FE_BE ||
            request.requestedDataSources.any(DevAppDatabaseSettings::isAppDatabaseSource)
        ) {
            return
        }
        val appId = checkNotNull(request.app.id)
        val usesDatabase =
            appDatabaseRepository.findActive(appId, AppDbEnv.PROD) != null ||
                appDatabaseRepository.findActive(appId, AppDbEnv.DEV) != null
        if (usesDatabase) {
            throw BusinessException(
                ErrorCode.INVALID_REQUEST,
                listOf(
                    kr.co.gscode.deployment.global.error.ErrorResponse
                        .FieldError("dataSourceIds", "기존 앱 DB 데이터를 보존하려면 앱 전용 DB 선택을 유지해야 합니다."),
                ),
            )
        }
    }

    fun applies(request: PublishRequest): Boolean =
        appDatabaseService.isEnabled &&
            request.app.type == AppType.FE_BE &&
            request.requestedDataSources.any(DevAppDatabaseSettings::isAppDatabaseSource) &&
            !(
                request.imageName == request.app.deployImageName &&
                    appDatabaseRepository.findActive(checkNotNull(request.app.id), AppDbEnv.PROD) != null
            )

    /**
     * APR-03에서 승인을 전환 중(PROMOTING)으로 기록합니다. 호출하는 쪽이 앱·요청 행을 잠그고 부릅니다.
     * 1차 용량 확인(ERR-ADB-01)과 심사한 release가 개발 주소에 있는지(ERR-DEP-09)를 먼저 보고, 안 되면 승인하지 않습니다.
     */
    fun start(
        request: PublishRequest,
        reviewer: Member,
        comment: String?,
        decidedAt: OffsetDateTime,
    ) {
        appDatabaseService.checkCapacity()
        deployManifestService.reviewedRelease(request.app, request.imageName)
        request.startPromotion(reviewer, comment, decidedAt)
        eventPublisher.publishEvent(AppDatabasePromotionStarted(checkNotNull(request.id)))
        log.info("공개 승인 전환을 시작합니다. projectId={} publishRequestId={}", request.app.id, request.id)
    }

    @TransactionalEventListener(fallbackExecution = true)
    fun onStarted(event: AppDatabasePromotionStarted) {
        dispatch { runSafely(event.publishRequestId) { promote(event.publishRequestId) } }
    }

    /** 1~7단계를 진행합니다. 테스트가 직접 부릅니다. */
    fun promote(publishRequestId: Long) {
        val target = load(publishRequestId) ?: return
        if (target.step != PromotionStep.RESERVE_SPACE) return

        // 1. 앱 DB 역할·접속 수단(멱등)과 심사한 release를 확인하고 새 공개 DB 몫을 예약합니다. 공용 데이터·Athena·오브젝트 스토리지 권한도 먼저 줍니다.
        val requested = requestedDataSources(publishRequestId)
        val sharedData = sharedDataService.releaseValue?.takeIf { sharedDataService.uses(target.app, requested) }
        val dataLake = dataLakeService.releaseValue(target.appId)?.takeIf { dataLakeService.uses(target.app, requested) }
        val reserved =
            attempt(target, MESSAGE_RESERVE_FAILED) {
                appDatabaseService.prepareApp(target.appId)
                sharedDataService.prepare(target.app, requested)
                dataLakeService.prepare(target.app, requested)
                appDatabaseService.reserve(target.appId, AppDbEnv.PROD, publishRequestId = publishRequestId)
            } ?: return
        val previous = appDatabaseRepository.findActive(target.appId, AppDbEnv.PROD)

        // 2. 이전 공개 DB 쓰기 잠금
        if (!move(target, PromotionStep.LOCK_WRITES)) return
        if (previous != null) {
            attempt(target, MESSAGE_LOCK_FAILED) { appDatabaseService.lockWrites(target.appId) } ?: return
        }

        // 3. 새 공개 DB 만들기·복제
        if (!move(target, PromotionStep.CLONE)) return
        attempt(target, MESSAGE_CLONE_FAILED) { appDatabaseService.build(reserved.id, previous?.id) } ?: return
        log.info("새 공개 DB를 만들었습니다. publishRequestId={} database={} source={}", publishRequestId, reserved.name, previous?.name)

        // 4·5. 심사한 release를 새 공개 DB로 커밋하고 마이그레이션·재시작을 기다립니다.
        if (!move(target, PromotionStep.MIGRATE)) return
        val committed =
            attempt(target, MESSAGE_COMMIT_FAILED) {
                Holder(
                    target.release?.let {
                        deployManifestService.setReleaseDatabase(
                            target.app,
                            it,
                            ReleaseDatabase(reserved.name, AppDbEnv.PROD.code),
                            sharedData,
                            dataLake,
                        )
                    },
                )
            } ?: return
        if (!awaitRollout(target, reserved, committed.value)) return

        switchRoute(publishRequestId)
    }

    /**
     * 6·7단계: 공개 주소를 바꾸고 쓰기 잠금을 푼 뒤 승인으로 끝냅니다. 중단 복구가 `SWITCH_ROUTE`·`UNLOCK_WRITES`에서 다시 부릅니다.
     * 주소를 바꾸지 못하면(배포 정의 커밋 실패) 몇 번 다시 해 보고, 그래도 안 되면 아무것도 바뀌지 않은 것이므로 실패 처리로 끝냅니다.
     */
    fun switchRoute(publishRequestId: Long) {
        val target = load(publishRequestId) ?: return
        if (target.step.isBeforeSwitch || target.step == PromotionStep.SWITCH_ROUTE) {
            if (!move(target, PromotionStep.SWITCH_ROUTE)) return
            val switched = retry("공개 주소 전환", publishRequestId) { switchInLock(publishRequestId) }
            if (switched == null) {
                fail(publishRequestId, MESSAGE_SWITCH_FAILED, force = true)
                return
            }
            if (!switched) return
        }

        // 7. 이전 공개 DB를 닫고 쓰기 잠금을 풉니다. 풀지 못하면 전환 중으로 남겨, 다시 뜰 때 이어 갑니다.
        val retired =
            appDatabaseRepository.findLive(target.appId).filter {
                it.env == AppDbEnv.PROD &&
                    it.status == AppDatabaseStatus.RETIRED
            }
        val unlocked =
            retry("쓰기 잠금 해제", publishRequestId) {
                retired.forEach { appDatabaseService.closeRetired(it.id) }
                if (retired.isNotEmpty()) appDatabaseService.unlockWrites(target.appId)
                true
            }
        if (unlocked == null) {
            log.error("공개 DB 쓰기 잠금을 풀지 못했습니다. 자동 복구 주기에 다시 시도합니다. publishRequestId={}", publishRequestId)
            return
        }
        val testDatabase =
            transactionTemplate.execute {
                appRepository.findByIdForUpdate(target.appId)
                val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return@execute null
                if (request.status != PublishRequestStatus.PROMOTING) return@execute null
                request.completePromotion()
                accessCache.appsChanged()
                reviewResultNotifier.notify(request, ReviewDecision.APPROVE)
                eventPublisher.publishEvent(ReleaseApproved(publishRequestId, request.imageName))
                // 심사에 쓴 테스트 DB는 이제 아무 pod도 쓰지 않습니다(확인용 주소도 승격한 release를 가리킴).
                appDatabaseRepository.findActive(target.appId, AppDbEnv.DEV)?.also { appDatabaseRepository.retire(it.id) }
            }
        log.info("공개 승인 전환을 마쳤습니다. projectId={} publishRequestId={}", target.appId, publishRequestId)
        quietly("공용 데이터 권한 맞추기", publishRequestId) { sharedDataService.syncGranted(target.appId) }
        quietly("Athena·오브젝트 스토리지 권한 맞추기", publishRequestId) { dataLakeService.syncGranted(target.appId) }
        (retired + listOfNotNull(testDatabase)).forEach(::dropRetiredQuietly)
    }

    /**
     * 배포 플랫폼이 다시 뜨면 전환 중인 요청을 정리합니다. 공개 주소를 바꾸기 전에 멈췄으면 실패로 끝내고(새 복제본 삭제·잠금 해제),
     * 바꾼 뒤면 남은 단계(잠금 해제·승인·정리)를 이어 갑니다. 작업 스레드는 배포 플랫폼 pod마다 있으므로 복제 수 1을 전제로 합니다.
     * 앱 DB 전환이 없는 승인은 [ApprovalPublisher]가 정리합니다.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recover() {
        if (!appDatabaseService.isEnabled) return
        publishRequestRepository.findIdsByStatus(PublishRequestStatus.PROMOTING).filterNot(approvalPublisher::owns).forEach { id ->
            dispatch { runSafely(id) { resume(id) } }
        }
    }

    /** 주소 전환 뒤 잠금 해제가 실패한 작업은 서버 재시작 없이도 이어서 마무리한다. */
    fun retryPendingUnlocks() {
        publishRequestRepository.findIdsByStatus(PublishRequestStatus.PROMOTING).forEach { id ->
            if (load(id)?.step == PromotionStep.UNLOCK_WRITES) dispatch { runSafely(id) { switchRoute(id) } }
        }
    }

    fun resume(publishRequestId: Long) {
        val target = load(publishRequestId) ?: return
        log.warn("멈춘 공개 승인 전환을 정리합니다. publishRequestId={} step={}", publishRequestId, target.step)
        if (target.step.isBeforeSwitch) fail(publishRequestId, MESSAGE_INTERRUPTED) else switchRoute(publishRequestId)
    }

    /** 앱·요청 행을 잠그고 새 공개 DB로 바꾼 뒤 공개 주소를 커밋합니다. 커밋이 마지막이라 실패하면 DB 쪽도 되돌려집니다. */
    private fun switchInLock(publishRequestId: Long): Boolean =
        transactionTemplate.execute {
            val appId = publishRequestRepository.findAppIdById(publishRequestId) ?: return@execute false
            val app = appRepository.findByIdForUpdate(appId) ?: return@execute false
            val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return@execute false
            if (request.status != PublishRequestStatus.PROMOTING) return@execute false
            appDatabaseRepository
                .findByPublishRequest(publishRequestId)
                ?.takeIf { it.status == AppDatabaseStatus.CREATING }
                ?.let { appDatabaseService.activate(it.id) }
            app.publish(request.imageName, request.requestedDataSources, checkNotNull(request.closedAt))
            request.movePromotion(PromotionStep.UNLOCK_WRITES, now())
            deployManifestService.promote(app, request.imageName)
            true
        } == true

    /** 마이그레이션 Job과 새 pod를 기다립니다. 실패하거나 시간을 넘으면 실패 처리로 끝내고 false입니다. */
    private fun awaitRollout(
        target: Target,
        database: AppDatabase,
        commit: ManifestCommit?,
    ): Boolean {
        val release = target.release ?: return true
        var deadline = Instant.now(clock).plus(stepTimeout)
        var migrated = false
        while (true) {
            val rollout =
                try {
                    deployManifestService.promotionRollout(target.app, release, commit)
                } catch (e: BusinessException) {
                    log.warn("공개 전환 반영을 확인하지 못했습니다. 다시 확인합니다. publishRequestId={} code={}", target.id, e.errorCode.code)
                    null
                }
            if (rollout != null) {
                if (rollout.migrated && !migrated) {
                    migrated = true
                    rollout.job?.duration?.let {
                        runCatching {
                            appDatabaseService.recordMigrationDuration(
                                database.id,
                                it.toMillis().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                            )
                        }
                    }
                    if (!move(target, PromotionStep.RESTART)) return false
                    deadline = Instant.now(clock).plus(stepTimeout)
                }
                if (rollout.healthy) return true
                if (rollout.failed) {
                    fail(target.id, if (migrated) MESSAGE_RESTART_FAILED else migrationFailure(target, release, rollout.job))
                    return false
                }
            }
            if (!Instant.now(clock).isBefore(deadline)) {
                fail(target.id, if (migrated) MESSAGE_RESTART_FAILED else MESSAGE_MIGRATION_TIMEOUT)
                return false
            }
            Thread.sleep(pollInterval.toMillis())
        }
    }

    /**
     * 실패 처리(6절 「실패 처리」 1~5): release를 테스트 DB로 되돌리고, 새 복제본을 지우고, 쓰기 잠금을 푼 뒤 PROMOTION_FAILED로 끝내고 알립니다.
     * 공개 주소를 바꾼 뒤(`SWITCH_ROUTE` 이후)에는 되돌리지 않습니다. [force]는 주소 전환 커밋이 실패해 아무것도 바뀌지 않았을 때만 씁니다.
     */
    private fun fail(
        publishRequestId: Long,
        error: String,
        force: Boolean = false,
    ) {
        val target = load(publishRequestId) ?: return
        if (!target.step.isBeforeSwitch && !force) {
            log.error("공개 주소를 바꾼 뒤라 전환을 되돌리지 않습니다. publishRequestId={} step={}", publishRequestId, target.step)
            return
        }
        log.warn("공개 승인 전환이 실패해 되돌립니다. publishRequestId={} step={}", publishRequestId, target.step)
        if (target.release != null && target.step.ordinal >= PromotionStep.MIGRATE.ordinal) {
            val testDatabase =
                appDatabaseRepository
                    .findActive(
                        target.appId,
                        AppDbEnv.DEV,
                    )?.let { ReleaseDatabase(it.name, AppDbEnv.DEV.code) }
            quietly("release를 테스트 DB로 되돌리기", publishRequestId) {
                deployManifestService.setReleaseDatabase(target.app, target.release, testDatabase)
            }
        }
        appDatabaseRepository
            .findByPublishRequest(publishRequestId)
            ?.takeIf { it.status == AppDatabaseStatus.CREATING }
            ?.let { quietly("새 공개 DB 지우기", publishRequestId) { appDatabaseService.discard(it.id) } }
        if (appDatabaseRepository.findActive(target.appId, AppDbEnv.PROD) != null) {
            val unlocked = retry("쓰기 잠금 해제", publishRequestId) { appDatabaseService.unlockWrites(target.appId) }
            if (unlocked == null) log.error("공개 DB 쓰기 잠금을 풀지 못했습니다. 자동 복구 주기에 다시 시도하며 관리자에게 알립니다. projectId={}", target.appId)
        }
        transactionTemplate.executeWithoutResult {
            appRepository.findByIdForUpdate(target.appId)
            val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return@executeWithoutResult
            if (request.status != PublishRequestStatus.PROMOTING) return@executeWithoutResult
            request.failPromotion(error.take(MAX_ERROR_LENGTH))
            reviewResultNotifier.notifyPromotionFailed(request)
        }
        // 1단계에서 먼저 준 공용 데이터·Athena·오브젝트 스토리지 권한을 승인 전 상태(`granted_at`)로 되돌립니다. 실패하면 주기 정리가 다시 합니다.
        quietly("공용 데이터 권한 되돌리기", publishRequestId) { sharedDataService.syncGranted(target.appId) }
        quietly("Athena·오브젝트 스토리지 권한 되돌리기", publishRequestId) { dataLakeService.syncGranted(target.appId) }
    }

    /**
     * 요청한 데이터 소스입니다. 트랜잭션 밖에서 쓰도록 읽어 둡니다(이름·종류·권한만 씀).
     * 요청-데이터 소스 연결은 지연 로딩이라 원소가 프록시이므로, 트랜잭션 안에서 실제 엔티티로 풀어 둡니다(S15P31A406-483).
     */
    private fun requestedDataSources(publishRequestId: Long): List<DataSource> =
        transactionTemplate
            .execute {
                publishRequestRepository
                    .findById(publishRequestId)
                    .orElse(null)
                    ?.requestedDataSources
                    ?.map { Hibernate.unproxy(it, DataSource::class.java) }
            }.orEmpty()

    private fun migrationFailure(
        target: Target,
        release: String,
        job: JobContainerState?,
    ): String {
        if (job == null || !job.isFinished) return MESSAGE_MIGRATION_FAILED.format("알 수 없음") + "\n\n마이그레이션 로그를 읽지 못했습니다."
        val log =
            runCatching { deployManifestService.promotionMigrationLog(target.app, release, job, LOG_TAIL_LINES) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        return buildString {
            append(MESSAGE_MIGRATION_FAILED.format(job.exitCode))
            if (log == null) {
                append("\n\n마이그레이션 로그를 읽지 못했습니다. 로컬에서 같은 마이그레이션을 실행해 확인해 주세요.")
            } else {
                append("\n\n--- 마이그레이션 로그(끝 ").append(LOG_TAIL_LINES).append("줄) ---\n")
                append(BuildLogMasker.mask(log).takeLast(MAX_ERROR_LENGTH - 1_000))
            }
        }
    }

    /** 전환 중인 요청을 읽습니다. 끝났으면 null입니다. 심사한 release는 저장소 설정이 없거나 digest가 없는 산출물이면 null입니다. */
    private fun load(publishRequestId: Long): Target? =
        transactionTemplate
            .execute {
                val request = publishRequestRepository.findById(publishRequestId).orElse(null) ?: return@execute null
                if (request.status != PublishRequestStatus.PROMOTING) return@execute null
                Triple(checkNotNull(request.app.id), request.imageName, checkNotNull(request.promotionStep))
            }?.let { (appId, imageName, step) ->
                // 요청의 앱은 지연 로딩 프록시라, 트랜잭션 밖에서 쓸 앱은 따로 읽습니다.
                val app = appRepository.findById(appId).orElse(null) ?: return null
                val release = runCatching { deployManifestService.reviewedRelease(app, imageName) }
                Target(publishRequestId, appId, app, imageName, step, release.getOrNull(), release.exceptionOrNull())
            }

    /** 다음 단계로 넘어갑니다. 그사이 전환이 끝났으면 false입니다. */
    private fun move(
        target: Target,
        step: PromotionStep,
    ): Boolean =
        transactionTemplate.execute {
            publishRequestRepository.findByIdForUpdate(target.id)?.movePromotion(step, now()) == true
        } == true

    /** 지금 단계의 일을 합니다. 실패하면 그 단계에서 실패 처리로 끝내고 null입니다. 심사한 release를 찾지 못했으면 바로 실패입니다. */
    private fun <T : Any> attempt(
        target: Target,
        message: String,
        block: () -> T,
    ): T? =
        try {
            target.releaseError?.let { throw it }
            block()
        } catch (e: Exception) {
            log.error("공개 승인 전환 단계가 실패했습니다. publishRequestId={}", target.id, e)
            fail(target.id, messageOf(e, message))
            null
        }

    /** 배포 정의·DB가 잠깐 안 될 때를 위해 몇 번 다시 해 봅니다. 끝내 안 되면 null입니다. */
    private fun <T : Any> retry(
        what: String,
        publishRequestId: Long,
        block: () -> T,
    ): T? {
        repeat(RETRIES) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                log.warn("{}에 실패했습니다. publishRequestId={} attempt={}", what, publishRequestId, attempt + 1, e)
                if (attempt + 1 < RETRIES) Thread.sleep(pollInterval.toMillis())
            }
        }
        return null
    }

    private fun quietly(
        what: String,
        publishRequestId: Long,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.error("{}에 실패했습니다. publishRequestId={}", what, publishRequestId, e)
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
        publishRequestId: Long,
        block: () -> Unit,
    ) {
        if (!active.add(publishRequestId)) return
        try {
            block()
        } catch (e: Exception) {
            log.error("공개 승인 전환이 예기치 않게 실패했습니다. publishRequestId={}", publishRequestId, e)
            runCatching { fail(publishRequestId, MESSAGE_UNEXPECTED) }
        } finally {
            active.remove(publishRequestId)
        }
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock)

    @PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    private data class Target(
        val id: Long,
        val appId: Long,
        val app: App,
        val imageName: String,
        val step: PromotionStep,
        val release: String? = null,
        val releaseError: Throwable? = null,
    )

    /** null도 담아 결과로 돌려주기 위한 상자입니다. */
    private data class Holder<T>(
        val value: T?,
    )

    companion object {
        private const val WORKERS = 2
        private const val RETRIES = 3
        const val LOG_TAIL_LINES = 100
        private const val MAX_ERROR_LENGTH = 16_000
        val STEP_TIMEOUT: Duration = Duration.ofMinutes(10)
        val POLL_INTERVAL: Duration = Duration.ofSeconds(5)

        private const val KEEP = "지금 공개 중인 버전과 공개 DB, 확인용 배포는 그대로입니다."
        private const val RETRY_PLATFORM = "앱 코드 문제가 아닙니다. 확인용 배포부터 다시 해 공개 요청을 새로 올리고, 계속 실패하면 관리자에게 문의해 주세요."

        const val MESSAGE_RESERVE_FAILED = "새 공개 DB를 준비하지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_LOCK_FAILED = "이전 공개 DB의 쓰기를 잠그지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_CLONE_FAILED = "새 공개 DB를 만들거나 공개 데이터를 복제하지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_COMMIT_FAILED = "새 공개 DB를 배포 정의에 넣지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_MIGRATION_FAILED =
            "마이그레이션(Flyway)이 새 공개 DB에서 실패했습니다(종료 코드 %s). 마이그레이션 트랜잭션은 롤백되었고 $KEEP " +
                "아래 로그를 보고 src/main/resources/db/migration의 SQL을 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올려 주세요."
        const val MESSAGE_MIGRATION_TIMEOUT =
            "마이그레이션이 제한 시간(10분) 안에 끝나지 않았거나 시작하지 못했습니다. $KEEP " +
                "마이그레이션이 너무 오래 걸리지 않는지 확인하고 고친 뒤 공개 요청을 새로 올려 주세요."
        const val MESSAGE_RESTART_FAILED =
            "마이그레이션은 끝났지만 새 버전이 공개 DB로 제한 시간 안에 뜨지 못했습니다. $KEEP " +
                "확인용 주소의 앱 로그(get_app_logs)에서 기동 오류를 확인하고 고친 뒤 공개 요청을 새로 올려 주세요."
        const val MESSAGE_SWITCH_FAILED = "공개 주소를 바꾸지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_INTERRUPTED = "배포 플랫폼이 다시 시작돼 공개 전환을 마치지 못했습니다. $KEEP $RETRY_PLATFORM"
        const val MESSAGE_UNEXPECTED = "공개 전환 중 배포 플랫폼에서 알 수 없는 오류가 났습니다. $KEEP $RETRY_PLATFORM"

        /** 앱 DB 공간 부족(ERR-ADB-01)과 개발 주소의 release가 심사한 산출물이 아님(ERR-DEP-09)은 그 문구를 그대로 씁니다. */
        fun messageOf(
            error: Throwable,
            fallback: String,
        ): String {
            if (error is BusinessException &&
                error.errorCode in setOf(ErrorCode.APP_DB_SPACE_EXHAUSTED, ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
            ) {
                return "${error.errorCode.message} (${error.errorCode.code}) $KEEP"
            }
            return fallback
        }
    }
}
