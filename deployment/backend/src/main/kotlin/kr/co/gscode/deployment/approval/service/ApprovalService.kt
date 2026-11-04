package kr.co.gscode.deployment.approval.service

import kr.co.gscode.deployment.approval.dto.ApprovalDetailResponse
import kr.co.gscode.deployment.approval.dto.ApprovalSummaryResponse
import kr.co.gscode.deployment.approval.dto.ReviewResultResponse
import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.notification.service.ReviewResultNotifier
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.publish.repository.findPreviousApproval
import kr.co.gscode.deployment.releasetag.ReleaseApproved
import kr.co.gscode.deployment.securityscan.SecurityScanService
import kr.co.gscode.deployment.shareddata.SharedDataService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/**
 * 공개 배포 요청을 조회하고 승인·보완 요청합니다.
 * 승인자를 요청마다 지정하지 않고, 승인 권한([REVIEWER_ROLES])이 있는 회원 누구나 처리합니다. 단, 자기 요청은 처리할 수 없습니다.
 */
@Service
@Transactional(readOnly = true)
class ApprovalService(
    private val publishRequestRepository: PublishRequestRepository,
    private val memberRepository: MemberRepository,
    private val addresses: ServiceAddressProperties,
    private val deployManifestService: DeployManifestService,
    private val accessCache: kr.co.gscode.deployment.global.config.AccessCacheNotifications,
    private val reviewResultNotifier: ReviewResultNotifier,
    private val appRepository: AppRepository,
    private val appCleanupGuard: AppCleanupGuard,
    private val appDatabasePromoter: AppDatabasePromoter,
    private val sharedDataService: SharedDataService,
    private val dataLakeService: DataLakeService,
    private val eventPublisher: ApplicationEventPublisher,
    private val securityScanService: SecurityScanService,
) {
    /**
     * APR-01 승인 목록. 승인 대기만 고르면 오래 기다린 요청부터, 그 밖에는 최근에 처리한 요청부터 보여 줍니다.
     * [statuses]를 비우면 승인 대기(PENDING)만 봅니다.
     */
    fun list(
        memberId: Long,
        statuses: Set<PublishRequestStatus>,
        projectId: Long?,
        requesterId: Long?,
        page: Int,
        size: Int,
    ): PageResponse<ApprovalSummaryResponse> {
        findReviewer(memberId)
        val wanted = statuses.ifEmpty { setOf(PublishRequestStatus.PENDING) }
        val sort =
            if (wanted == setOf(PublishRequestStatus.PENDING)) {
                Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"))
            } else {
                Sort.by(Sort.Order.desc("closedAt").nullsLast(), Sort.Order.desc("id"))
            }
        val result = publishRequestRepository.search(wanted, projectId, requesterId, PageRequest.of(page - 1, size, sort))
        return PageResponse(
            data = result.content.map { ApprovalSummaryResponse.of(it, publishRequestRepository.findPreviousApproval(it)) },
            page = page,
            totalCount = result.totalElements,
        )
    }

    /** APR-02 승인 요청 상세. 요청된 데이터 소스와 권한, 신규 여부, 보안 검사 결과와 지금 승인할 수 없는 까닭을 함께 돌려줍니다. */
    fun get(
        memberId: Long,
        publishRequestId: Long,
    ): ApprovalDetailResponse {
        findReviewer(memberId)
        val request =
            publishRequestRepository.findByIdOrNull(publishRequestId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        return ApprovalDetailResponse.of(
            request,
            publishRequestRepository.findPreviousApproval(request),
            addresses,
            if (request.isPending) securityScanService.approvalBlock(request) else null,
        )
    }

    /**
     * 승인 대기 중인 요청에 판정을 기록합니다. 요청 행을 잠근 뒤 상태를 확인하므로, 여러 승인자가 동시에 처리해도 하나만 성공하고
     * 나머지는 ERR-APR-01을 받습니다. 승인은 앱 상태를 운영 중으로 바꾸므로 그보다 먼저 앱 행을 잠급니다. 개발 배포·공개 요청·운영 관리와
     * 같은 순서(앱 → 요청)라 서로 기다리다 막히지 않고, 운영 관리 정리 작업이 진행 중인 앱은 승인하지 않습니다(ERR-SVC-01, [AppCleanupGuard]).
     * 중지를 마친(`STOPPED`) 앱도 승인하며, 승인과 함께 새 버전으로 다시 운영합니다(S15P31A406-399, [App.publish]).
     *
     * 승인하면 앱을 운영 중으로 바꾸고 승인한 이미지를 공개 이미지로 기록합니다. 앱마다 심사는 하나만 있고 심사 중에는 개발 배포를 할 수 없으므로,
     * 지금 떠 있는 개발 pod가 승인한 이미지입니다. 요청된 데이터 소스는 전부 승인하고 앱의 데이터 소스를 그와 같게 맞춥니다.
     * 일부라도 허용할 수 없으면 승인하지 않고 보완 요청합니다.
     * 공개 주소를 그 pod로 돌리는 라우팅 변경은 배포 정의 저장소 커밋입니다([DeployManifestService.promote]). 커밋에 실패하면 승인을 되돌리고
     * ERR-COMMON-07(502)로 응답합니다.
     * 승인한 데이터 소스에 공용 데이터 DB 테이블이 있으면 공개 제한 계정에 그 권한을 주고 공개 release에 공용 데이터 DB를 적습니다
     * ([SharedDataService.applyToProd], [ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md)). Athena 테이블·오브젝트 스토리지도
     * 같이 공개 제한 계정의 Pod Identity 세션 정책과 공개 release의 `dataLake`로 줍니다([DataLakeService.applyToProd], ADR 0043). 확인용 pod는 받지 않습니다.
     * 승인은 공개 요청 보안 검사(Trivy·거버넌스 RAG) 결과가 나온 뒤에만 받습니다(ERR-APR-03, [SecurityScanService.requireReviewResults], ADR 0047 결정 4).
     * 결과가 `FAIL`이어도 승인할 수 있고, 보완 요청은 결과와 관계없이 받습니다.
     * 판정 결과는 같은 트랜잭션에서 요청자와 앱 담당자에게 플랫폼 알림으로 남기고, 커밋된 뒤 Teams·Outlook으로도 보냅니다([ReviewResultNotifier]).
     * 승인이 커밋되면 승인한 산출물에 ECR `release-{공개 요청 ID}` 태그를 붙입니다([ReleaseApproved], S15P31A406-445). 붙이지 못해도 승인은 그대로입니다.
     *
     * 지금 공개된 버전과 같은 버전의 요청(S15P31A406-423)은 코드가 그대로이므로 이미지·release를 바꾸지 않고(승격 커밋 없음), 승인한 요청의
     * 공개 범위(가장 최근 승인 요청의 값)와 데이터 권한만 반영합니다. 앱 DB를 쓰는 앱도 공개 DB를 새로 복제·교체하지 않고 지금 공개 DB를 그대로 씁니다
     * ([AppDatabasePromoter.applies]). 중지된 앱은 승인과 함께 지금 공개 release를 다시 켜([DeployManifestService.setRunning]) 운영합니다.
     *
     * 앱 DB를 쓰는 앱([AppDatabasePromoter.applies])의 승인은 비동기 전환입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절).
     * 요청을 PROMOTING으로 두고 바로 돌려주며(APR-03 202), 공개 DB 복제·마이그레이션·재시작·주소 전환이 끝나면 승인(APPROVED)과 알림,
     * 실패하면 PROMOTION_FAILED와 실패 알림입니다. 앱은 전환을 마칠 때 운영 중이 됩니다.
     * 전환하지 않는 승인인데 공개할 release가 테스트 DB를 쓰면(요청에 「앱 전용 DB」가 빠짐) 아무것도 바꾸지 않고 ERR-ADB-14(409)입니다
     * ([DeployManifestService.requireNoTestDatabase], S15P31A406-511).
     */
    @Transactional
    fun decide(
        memberId: Long,
        publishRequestId: Long,
        decision: ReviewDecision,
        reason: String?,
    ): ReviewResultResponse {
        val reviewer = findReviewer(memberId)
        val comment = reason?.trim()?.ifEmpty { null }
        if (decision.requiresReason && comment == null) throw BusinessException(ErrorCode.APPROVAL_REASON_REQUIRED)

        val appId = publishRequestRepository.findAppIdById(publishRequestId) ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        val app = appRepository.findByIdForUpdate(appId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val request =
            publishRequestRepository.findByIdForUpdate(publishRequestId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (request.requester.id == reviewer.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (!request.isPending) throw BusinessException(ErrorCode.APPROVAL_ALREADY_DECIDED)
        if (decision == ReviewDecision.APPROVE) securityScanService.requireReviewResults(request)
        if (decision == ReviewDecision.APPROVE) appCleanupGuard.requireNotInCleanup(app)

        val decidedAt = OffsetDateTime.now()
        if (decision == ReviewDecision.APPROVE && appDatabasePromoter.applies(request)) {
            appDatabasePromoter.start(request, reviewer, comment, decidedAt)
            return ReviewResultResponse.of(request)
        }
        if (decision == ReviewDecision.APPROVE) {
            deployManifestService.requireNoTestDatabase(app, request.imageName)
            dataLakeService.check(app, request.requestedDataSources)
        }
        request.decide(decision, reviewer, comment, decidedAt)
        if (decision == ReviewDecision.APPROVE) {
            val sameVersion = request.imageName == app.deployImageName
            val stopped = app.status == AppStatus.STOPPED
            app.publish(request.imageName, request.requestedDataSources, decidedAt)
            when {
                !sameVersion -> deployManifestService.promote(app, request.imageName)
                stopped -> deployManifestService.setRunning(app, RouteEnv.PROD, running = true)
            }
            sharedDataService.applyToProd(app)
            dataLakeService.applyToProd(app)
            accessCache.appsChanged()
            eventPublisher.publishEvent(ReleaseApproved(checkNotNull(request.id), request.imageName))
        }
        reviewResultNotifier.notify(request, decision)
        return ReviewResultResponse.of(request)
    }

    private fun findReviewer(memberId: Long): Member {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.role !in REVIEWER_ROLES) throw BusinessException(ErrorCode.FORBIDDEN)
        return member
    }

    private companion object {
        /** 관리자도 플랫폼 안에서 배포를 승인할 수 있습니다(10/06 멘토링). */
        val REVIEWER_ROLES = setOf(MemberRole.REVIEWER, MemberRole.ADMIN)
    }
}
