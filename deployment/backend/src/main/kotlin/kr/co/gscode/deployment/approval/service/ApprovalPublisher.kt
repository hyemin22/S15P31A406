package kr.co.gscode.deployment.approval.service

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.notification.service.ReviewResultNotifier
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PromotionStep
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.releasetag.ReleaseApproved
import kr.co.gscode.deployment.shareddata.SharedDataService
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 앱 DB 전환이 없는 공개 승인을 시작했습니다. 승인 트랜잭션이 커밋된 뒤 [ApprovalPublisher]가 별도 스레드에서 반영합니다. */
data class ApprovalPublishStarted(
    val publishRequestId: Long,
)

/**
 * 앱 DB 전환이 없는 공개 승인(APR-03)을 비동기로 반영합니다. 배포 정의 저장소 커밋(승격·공용 데이터·Athena)이 하나에 몇 초씩 걸려
 * 승인 요청이 화면의 제한 시간을 넘겼기 때문입니다(S15P31A406-512). 승인은 판정만 PROMOTING(단계 `SWITCH_ROUTE`)으로 기록하고 202로 답하며,
 * 커밋된 뒤 이 서비스가 앱·요청 행을 잠그고 공개 주소 전환([DeployManifestService.promote], 같은 버전이면 중지된 앱만 다시 켬)과
 * 공용 데이터([SharedDataService.applyToProd], ADR 0041)·Athena·오브젝트 스토리지([DataLakeService.applyToProd], ADR 0043) 권한 반영을 마친 뒤
 * 승인(APPROVED)으로 끝내고 알립니다. 커밋되면 승인한 산출물에 ECR `release-{공개 요청 ID}` 태그를 붙입니다([ReleaseApproved]).
 *
 * 반영하다 실패하면(배포 정의 저장소·AWS·공용 데이터 DB 장애) 승인을 되돌려 승인 대기(PENDING)로 돌립니다. 승인자가 다시 승인하면 됩니다.
 * 이미 커밋한 배포 정의는 남지만 같은 내용이면 다시 커밋하지 않으므로 다시 승인해도 됩니다. 배포 플랫폼이 반영 중에 다시 뜨면 같은 방법으로 승인 대기로 되돌립니다.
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

    /** 승인을 반영합니다. 실패하면 승인 대기로 되돌립니다. 테스트가 직접 부릅니다. */
    fun publish(publishRequestId: Long) {
        try {
            transactionTemplate.executeWithoutResult { publishInLock(publishRequestId) }
        } catch (e: Exception) {
            log.error("공개 승인을 반영하지 못해 승인 대기로 되돌립니다. publishRequestId={}", publishRequestId, e)
            revert(publishRequestId)
        }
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

    private fun publishInLock(publishRequestId: Long) {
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
        sharedDataService.applyToProd(app)
        dataLakeService.applyToProd(app)
        request.completePublish()
        accessCache.appsChanged()
        eventPublisher.publishEvent(ReleaseApproved(publishRequestId, request.imageName))
        reviewResultNotifier.notify(request, ReviewDecision.APPROVE)
        log.info("공개 승인을 반영했습니다. projectId={} publishRequestId={}", appId, publishRequestId)
    }

    private fun revert(publishRequestId: Long) {
        try {
            transactionTemplate.executeWithoutResult {
                val appId = publishRequestRepository.findAppIdById(publishRequestId) ?: return@executeWithoutResult
                appRepository.findByIdForUpdate(appId)
                val request = publishRequestRepository.findByIdForUpdate(publishRequestId) ?: return@executeWithoutResult
                if (request.status == PublishRequestStatus.PROMOTING) request.revertPublish()
            }
        } catch (e: Exception) {
            log.error("공개 승인을 승인 대기로 되돌리지 못했습니다. 배포 플랫폼을 다시 띄우면 다시 되돌립니다. publishRequestId={}", publishRequestId, e)
        }
    }

    @PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    private companion object {
        const val WORKERS = 2
    }
}
