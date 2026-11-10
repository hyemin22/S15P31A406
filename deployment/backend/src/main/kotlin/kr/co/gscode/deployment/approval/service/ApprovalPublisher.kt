package kr.co.gscode.deployment.approval.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ManifestCommit
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.notification.service.ReviewResultNotifier
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PromotionStep
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.releasetag.ReleaseApproved
import kr.co.gscode.deployment.sampledata.DevSampleValues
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

/** 앱 DB 전환이 없는 공개 승인을 시작했습니다. 승인 트랜잭션이 커밋된 뒤 [ApprovalPublisher]가 별도 스레드에서 반영합니다. */
data class ApprovalPublishStarted(
    val publishRequestId: Long,
)

/**
 * 앱 DB 전환이 없는 공개 승인(APR-03)을 비동기로 반영합니다. 배포 정의 저장소 커밋이 하나에 몇 초씩 걸려 승인 요청이 화면의 제한 시간을
 * 넘겼기 때문입니다(S15P31A406-512). 승인은 판정만 PROMOTING(단계 `SWITCH_ROUTE`, 「승인됨 · 공개 전환 중」)으로 기록하고 202로 답하며,
 * 커밋된 뒤 이 서비스가 아래 순서로 반영합니다.
 *
 * 1. 요청한 데이터 소스대로 공용 데이터([SharedDataService.prepare], ADR 0041)·Athena·오브젝트 스토리지([DataLakeService.prepare], ADR 0043)
 *    권한과 공개 제한 계정 접속 수단을 먼저 준비하고, 공개할 release(새 버전이면 심사한 개발 주소의 release, 같은 버전이면 공개 release)에
 *    `sharedData`·`dataLake`를 한 커밋으로 적습니다([DeployManifestService.setReleaseData]).
 * 2. 값이 바뀌었으면 그 release pod가 공개 계정으로 다시 떠 Healthy가 되기를 기다립니다([DeployManifestService.promotionRollout]).
 *    그동안 공개 주소는 이전 공개 버전이 그대로 응답하고(첫 공개면 운영 중이 아니라 열리지 않음), 요청은 「승인됨 · 공개 전환 중」입니다.
 * 3. 앱·요청 행을 잠그고 앱을 운영 중으로 바꾼 뒤 공개 주소를 전환하고([DeployManifestService.promote], 같은 버전이면 중지된 앱만 다시 켬)
 *    승인(APPROVED)으로 끝내고 알립니다. 커밋되면 승인한 산출물에 ECR `release-{공개 요청 ID}` 태그를 붙입니다([ReleaseApproved]).
 *
 * 예전에는 공개 주소를 먼저 바꾸고 데이터 설정을 나중에 커밋한 뒤 바로 승인으로 끝내, 승인 알림 뒤 몇 분 동안 공개 주소의 pod가 데이터를
 * 받지 못했습니다(S15P31A406-564). 데이터를 받은 pod가 뜬 뒤에 주소를 바꾸므로 승인으로 바뀌면 바로 데이터를 씁니다.
 *
 * - 새 pod가 제한 시간([rolloutTimeout]) 안에 뜨지 못하거나 동기화가 실패하면 앱 코드·설정 문제이므로, release 데이터 설정과 권한을
 *   승인 전 상태로 되돌리고 PROMOTION_FAILED(승인되었으나 새 버전 기동 실패로 거부됨)로 끝내 알립니다. 지금 공개 중인 버전은 그대로입니다.
 * - 배포 정의 저장소·AWS·공용 데이터 DB 장애로 반영하지 못하면 같은 방법으로 되돌린 뒤 승인 대기(PENDING)로 돌립니다. 승인자가 다시 승인하면 됩니다.
 *   배포 플랫폼이 반영 중에 다시 뜨면 같은 방법으로 승인 대기로 되돌립니다.
 * 앱 DB를 쓰는 앱의 승인은 [AppDatabasePromoter]가 맡습니다.
 */
@Service
class ApprovalPublisher(
    private val appRepository: AppRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val deployManifestService: DeployManifestService,
    private val sharedDataService: SharedDataService,
    private val dataLakeService: DataLakeService,
    private val accessCache: AccessCacheNotifications,
    private val reviewResultNotifier: ReviewResultNotifier,
    private val eventPublisher: ApplicationEventPublisher,
    private val transactionTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor: ExecutorService =
        Executors.newFixedThreadPool(WORKERS) { Thread(it, "publish-approval").apply { isDaemon = true } }

    /** 작업을 별도 스레드에서 돌립니다. 테스트는 바로 실행하도록 바꿉니다. */
    var dispatch: (Runnable) -> Unit = { executor.execute(it) }

    /** 새 pod를 기다리는 최대 시간과 다시 확인하는 간격입니다. 테스트에서 줄입니다. */
    var rolloutTimeout: Duration = ROLLOUT_TIMEOUT
    var pollInterval: Duration = POLL_INTERVAL
    var clock: Clock = Clock.systemUTC()

    /**
     * APR-03에서 승인을 반영 중(PROMOTING)으로 기록합니다. 호출하는 쪽이 앱·요청 행을 잠그고 부릅니다.
     * 새 버전이면 심사한 release가 개발 주소에 있는지(ERR-DEP-09)를 먼저 보고, 아니면 승인하지 않습니다.
     */
    fun start(
        app: App,
        request: PublishRequest,
        reviewer: Member,
        comment: String?,
        decidedAt: OffsetDateTime,
    ) {
        if (request.imageName != app.deployImageName) deployManifestService.reviewedRelease(app, request.imageName)
        request.startPromotion(reviewer, comment, decidedAt, PromotionStep.SWITCH_ROUTE)
        eventPublisher.publishEvent(ApprovalPublishStarted(checkNotNull(request.id)))
    }

    @TransactionalEventListener(fallbackExecution = true)
    fun onStarted(event: ApprovalPublishStarted) {
        dispatch { publish(event.publishRequestId) }
    }

    /** 승인을 반영합니다. 새 pod가 뜨지 못하면 전환 실패로, 그 밖의 실패는 승인 대기로 되돌립니다. 테스트가 직접 부릅니다. */
    fun publish(publishRequestId: Long) {
        val target =
            try {
                load(publishRequestId) ?: return
            } catch (e: Exception) {
                log.error("공개 승인을 읽지 못해 승인 대기로 되돌립니다. publishRequestId={}", publishRequestId, e)
                revert(publishRequestId)
                return
            }
        try {
            // 1. 권한·접속 수단을 준비하고 공개할 release에 데이터 설정을 커밋합니다.
            val commit = applyData(target)
            // 2. 데이터를 받은 pod가 뜨기를 기다립니다.
            when (awaitRollout(target, commit)) {
                Rollout.HEALTHY -> Unit
                Rollout.FAILED -> return fail(target, MESSAGE_RESTART_FAILED)
                Rollout.TIMEOUT -> return fail(target, MESSAGE_RESTART_TIMEOUT)
                Rollout.GONE -> return
            }
            // 3. 공개 주소를 바꾸고 승인으로 끝냅니다.
            transactionTemplate.executeWithoutResult { switchInLock(publishRequestId) }
        } catch (e: Exception) {
            log.error("공개 승인을 반영하지 못해 승인 대기로 되돌립니다. publishRequestId={}", publishRequestId, e)
            revert(publishRequestId)
            return
        }
        log.info("공개 승인을 반영했습니다. projectId={} publishRequestId={}", target.appId, publishRequestId)
        // 받은 권한을 승인 상태(`granted_at`)대로 다시 맞춥니다. 이번 승인에서 빠진 데이터 소스의 권한도 여기서 거둡니다. 실패하면 주기 정리가 합니다.
        syncGrants(target.appId, publishRequestId)
    }

    /** 앱 DB 전환이 아닌 반영 중인 승인인지입니다. 앱 DB 전환은 `SWITCH_ROUTE`에 오기 전에 공개 DB를 예약하므로 그 행이 있습니다. */
    fun owns(publishRequestId: Long): Boolean =
        transactionTemplate.execute {
            val request = publishRequestRepository.findById(publishRequestId).orElse(null)
            request != null &&
                request.status == PublishRequestStatus.PROMOTING &&
                request.promotionStep == PromotionStep.SWITCH_ROUTE &&
                appDatabaseRepository.findByPublishRequest(publishRequestId) == null
        } == true

    /** 배포 플랫폼이 다시 뜨면 반영 중에 멈춘 승인을 승인 대기로 되돌립니다. 작업 스레드는 배포 플랫폼 pod마다 있으므로 복제 수 1을 전제로 합니다. */
    @EventListener(ApplicationReadyEvent::class)
    fun recover() {
        publishRequestRepository.findIdsByStatus(PublishRequestStatus.PROMOTING).filter(::owns).forEach { id ->
            log.warn("반영 중에 멈춘 공개 승인을 승인 대기로 되돌립니다. publishRequestId={}", id)
            dispatch { revert(id) }
        }
    }

    /**
     * 요청한 데이터 소스대로 권한·접속 수단을 준비하고 공개할 release에 데이터 설정을 커밋합니다. pod가 새 값으로 뜨기 전에 권한이 있어야 하므로
     * 권한을 먼저 줍니다. 커밋했으면 그 커밋, 바뀐 것이 없거나 적을 release가 없으면 null입니다.
     */
    private fun applyData(target: Target): ManifestCommit? {
        sharedDataService.prepare(target.app, target.requested)
        dataLakeService.prepare(target.app, target.requested)
        val release = target.release ?: return null
        return writeReleaseData(target.app, release, target.requested)
    }

    /**
     * [release]의 데이터 설정을 [dataSources]로 받을 값으로 적습니다. 백엔드가 없는 앱이거나 두 기능이 모두 꺼져 있으면 아무것도 하지 않고,
     * 꺼진 기능의 값은 지금 release 값 그대로 둡니다. 다만 확인용 샘플 값(`env: dev`, ADR 0055)은 공개 계정 값과 섞이면 앱 차트가 그리지 못하므로 지웁니다.
     */
    private fun writeReleaseData(
        app: App,
        release: String,
        dataSources: Collection<DataSource>,
    ): ManifestCommit? {
        if (app.type != AppType.FE_BE || (!sharedDataService.isEnabled && !dataLakeService.isEnabled)) return null
        val current = deployManifestService.releaseManifest(app, release) ?: return null
        val appId = checkNotNull(app.id)
        val sharedData =
            if (sharedDataService.isEnabled) {
                sharedDataService.releaseValue?.takeIf { sharedDataService.uses(app, dataSources) }
            } else {
                current.sharedData?.takeUnless { it.isSample }
            }
        val dataLake =
            if (dataLakeService.isEnabled) {
                dataLakeService.releaseValue(appId)?.takeIf { dataLakeService.uses(app, dataSources) }
            } else {
                current.dataLake?.takeUnless { it.isSample }
            }
        return deployManifestService.setReleaseData(app, release, sharedData, dataLake)
    }

    /** [commit]을 반영한 pod가 Healthy가 되기를 기다립니다. 커밋하지 않았으면 기다리지 않습니다. 그사이 반영이 끝났으면(되돌림 등) [Rollout.GONE]입니다. */
    private fun awaitRollout(
        target: Target,
        commit: ManifestCommit?,
    ): Rollout {
        val release = target.release
        if (commit == null || release == null) return Rollout.HEALTHY
        log.info("공개 승인의 데이터 설정을 받은 pod를 기다립니다. publishRequestId={} release={}", target.id, release)
        val deadline = Instant.now(clock).plus(rolloutTimeout)
        while (true) {
            if (!isPromoting(target.id)) return Rollout.GONE
            val rollout =
                try {
                    deployManifestService.promotionRollout(target.app, release, commit)
                } catch (e: BusinessException) {
                    log.warn("공개 승인 반영을 확인하지 못했습니다. 다시 확인합니다. publishRequestId={} code={}", target.id, e.errorCode.code)
                    null
                }
            if (rollout?.healthy == true) return Rollout.HEALTHY
            if (rollout?.failed == true) return Rollout.FAILED
            if (!Instant.now(clock).isBefore(deadline)) return Rollout.TIMEOUT
            Thread.sleep(pollInterval.toMillis())
        }
    }

    /** 앱·요청 행을 잠그고 앱을 운영 중으로 바꾼 뒤 공개 주소를 전환하고 승인으로 끝냅니다. 주소 전환 커밋이 실패하면 DB 쪽도 되돌려집니다. */
    private fun switchInLock(publishRequestId: Long) {
        val appId = publishRequestRepository.findAppIdById(publishRequestId) ?: return
        val app = appRepository.findByIdForUpdate(appId) ?: return
        val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return
        if (request.status != PublishRequestStatus.PROMOTING) return

        val sameVersion = request.imageName == app.deployImageName
        val stopped = app.status == AppStatus.STOPPED
        app.publish(request.imageName, request.requestedDataSources, checkNotNull(request.closedAt))
        when {
            !sameVersion -> deployManifestService.promote(app, request.imageName)
            stopped -> deployManifestService.setRunning(app, RouteEnv.PROD, running = true)
        }
        request.completePublish()
        accessCache.appsChanged()
        eventPublisher.publishEvent(ReleaseApproved(publishRequestId, request.imageName))
        reviewResultNotifier.notify(request, ReviewDecision.APPROVE)
    }

    /** 새 pod가 뜨지 못했습니다. release 데이터 설정을 되돌리고 전환 실패로 끝내 알린 뒤 권한을 승인 전 상태로 돌립니다. */
    private fun fail(
        target: Target,
        error: String,
    ) {
        log.warn("공개 승인의 새 pod가 뜨지 못해 전환 실패로 끝냅니다. publishRequestId={}", target.id)
        restoreReleaseData(target.appId, target.id)
        try {
            transactionTemplate.executeWithoutResult {
                appRepository.findByIdForUpdate(target.appId)
                val request = publishRequestRepository.findByIdForUpdate(target.id) ?: return@executeWithoutResult
                if (request.status != PublishRequestStatus.PROMOTING) return@executeWithoutResult
                request.failPromotion(error)
                reviewResultNotifier.notifyPromotionFailed(request)
            }
        } catch (e: Exception) {
            log.error("공개 승인을 전환 실패로 끝내지 못해 승인 대기로 되돌립니다. publishRequestId={}", target.id, e)
            revert(target.id)
            return
        }
        syncGrants(target.appId, target.id)
    }

    /** release 데이터 설정을 되돌리고 승인 대기로 돌린 뒤 권한을 승인 전 상태로 돌립니다. */
    private fun revert(publishRequestId: Long) {
        val appId =
            try {
                transactionTemplate.execute { publishRequestRepository.findAppIdById(publishRequestId) }
            } catch (e: Exception) {
                log.error("공개 승인을 승인 대기로 되돌리지 못했습니다. 배포 플랫폼을 다시 띄우면 다시 되돌립니다. publishRequestId={}", publishRequestId, e)
                return
            } ?: return
        restoreReleaseData(appId, publishRequestId)
        try {
            transactionTemplate.executeWithoutResult {
                appRepository.findByIdForUpdate(appId)
                val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return@executeWithoutResult
                if (request.status == PublishRequestStatus.PROMOTING) request.revertPublish()
            }
        } catch (e: Exception) {
            log.error("공개 승인을 승인 대기로 되돌리지 못했습니다. 배포 플랫폼을 다시 띄우면 다시 되돌립니다. publishRequestId={}", publishRequestId, e)
            return
        }
        syncGrants(appId, publishRequestId)
    }

    /**
     * 반영 중에 적은 release 데이터 설정을 승인 전 값으로 되돌립니다. 아직 반영 중인 요청만 봅니다.
     * 공개 주소가 가리키는 release면 지금 승인된(`granted_at`) 데이터 소스대로, 아니면(심사한 개발 주소의 release) 확인용 샘플 값으로 되돌립니다.
     * 확인용 pod(심사 전 코드)는 공개 데이터를 받지 않고 개발용 샘플만 받기 때문입니다(ADR 0041·0043·0055). 실패해도 되돌림은 이어 갑니다.
     */
    private fun restoreReleaseData(
        appId: Long,
        publishRequestId: Long,
    ) {
        try {
            val state =
                transactionTemplate.execute {
                    val request = publishRequestRepository.findById(publishRequestId).orElse(null) ?: return@execute null
                    if (request.status != PublishRequestStatus.PROMOTING) return@execute null
                    val app = appRepository.findById(appId).orElse(null) ?: return@execute null
                    val granted =
                        app.dataSources.filter { it.grantedAt != null }.map {
                            Hibernate.unproxy(
                                it.dataSource,
                                DataSource::class.java,
                            )
                        }
                    // 확인용 샘플 값은 앱의 데이터 소스(지연 로딩)로 정하므로 트랜잭션 안에서 구합니다.
                    val sample = DevSampleValues(sharedDataService.devReleaseValue(app), dataLakeService.devReleaseValue(app))
                    RestoreState(request.imageName, app.deployImageName, granted, sample)
                } ?: return
            val app = appRepository.findById(appId).orElse(null) ?: return
            val release = releaseOf(app, state.imageName, state.deployImageName) ?: return
            if (release == deployManifestService.prodRelease(app)) {
                writeReleaseData(app, release, state.granted)
            } else if (app.type == AppType.FE_BE) {
                deployManifestService.setReleaseData(app, release, state.sample.sharedData, state.sample.dataLake)
            }
        } catch (e: Exception) {
            log.error("공개 승인 release의 데이터 설정을 되돌리지 못했습니다. publishRequestId={}", publishRequestId, e)
        }
    }

    /** 공개할 release입니다. 새 버전이면 심사한 개발 주소의 release, 같은 버전이면 공개 release이고, 배포 정의를 쓰지 않으면 null입니다. */
    private fun releaseOf(
        app: App,
        imageName: String,
        deployImageName: String?,
    ): String? =
        if (imageName == deployImageName) {
            deployManifestService.prodRelease(app)
        } else {
            deployManifestService.reviewedRelease(app, imageName)
        }

    /** 반영 중인 요청을 읽습니다. 끝났으면 null입니다. 요청한 데이터 소스는 트랜잭션 밖에서 쓰도록 실제 엔티티로 풀어 둡니다(S15P31A406-483). */
    private fun load(publishRequestId: Long): Target? {
        val (appId, imageName, requested) =
            transactionTemplate.execute {
                val request = publishRequestRepository.findById(publishRequestId).orElse(null) ?: return@execute null
                if (request.status != PublishRequestStatus.PROMOTING) return@execute null
                Triple(
                    checkNotNull(request.app.id),
                    request.imageName,
                    request.requestedDataSources.map { Hibernate.unproxy(it, DataSource::class.java) },
                )
            } ?: return null
        // 요청의 앱은 지연 로딩 프록시라, 트랜잭션 밖에서 쓸 앱은 따로 읽습니다.
        val app = appRepository.findById(appId).orElse(null) ?: return null
        return Target(publishRequestId, appId, app, requested, releaseOf(app, imageName, app.deployImageName))
    }

    private fun isPromoting(publishRequestId: Long): Boolean =
        transactionTemplate.execute {
            publishRequestRepository.findById(publishRequestId).orElse(null)?.status == PublishRequestStatus.PROMOTING
        } == true

    private fun syncGrants(
        appId: Long,
        publishRequestId: Long,
    ) {
        runCatching { sharedDataService.syncGranted(appId) }
            .onFailure { log.warn("공용 데이터 권한을 맞추지 못했습니다. 다음 정리에서 다시 합니다. publishRequestId={}", publishRequestId, it) }
        runCatching { dataLakeService.syncGranted(appId) }
            .onFailure { log.warn("Athena·오브젝트 스토리지 권한을 맞추지 못했습니다. 다음 정리에서 다시 합니다. publishRequestId={}", publishRequestId, it) }
    }

    @PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    private data class Target(
        val id: Long,
        val appId: Long,
        val app: App,
        val requested: List<DataSource>,
        /** 데이터 설정을 적고 기다릴 release입니다. 배포 정의를 쓰지 않으면 null입니다. */
        val release: String?,
    )

    private enum class Rollout { HEALTHY, FAILED, TIMEOUT, GONE }

    private data class RestoreState(
        val imageName: String,
        val deployImageName: String?,
        val granted: List<DataSource>,
        val sample: DevSampleValues,
    )

    companion object {
        private const val WORKERS = 2
        val ROLLOUT_TIMEOUT: Duration = Duration.ofMinutes(10)
        val POLL_INTERVAL: Duration = Duration.ofSeconds(5)

        private const val KEEP = "지금 공개 중인 버전과 확인용 배포는 그대로입니다."
        const val MESSAGE_RESTART_FAILED =
            "새 버전을 공용 데이터·Athena·오브젝트 스토리지 설정으로 다시 띄우지 못했습니다(배포 동기화 실패). $KEEP " +
                "확인용 주소의 앱 로그(get_app_logs)에서 기동 오류를 확인하고 고친 뒤 공개 요청을 새로 올려 주세요."
        const val MESSAGE_RESTART_TIMEOUT =
            "새 버전이 공용 데이터·Athena·오브젝트 스토리지 설정으로 제한 시간(10분) 안에 뜨지 못했습니다. $KEEP " +
                "확인용 주소의 앱 로그(get_app_logs)에서 기동 오류를 확인하고 고친 뒤 공개 요청을 새로 올려 주세요."
    }
}
