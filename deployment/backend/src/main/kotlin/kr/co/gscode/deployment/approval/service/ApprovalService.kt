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
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.notification.service.ReviewResultNotifier
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.publish.repository.findPreviousApproval
import kr.co.gscode.deployment.securityscan.SecurityScanService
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
    private val reviewResultNotifier: ReviewResultNotifier,
    private val appRepository: AppRepository,
    private val appCleanupGuard: AppCleanupGuard,
    private val appDatabasePromoter: AppDatabasePromoter,
    private val approvalPublisher: ApprovalPublisher,
    private val dataLakeService: DataLakeService,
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
     * 승인은 판정을 PROMOTING(승인됨·반영 중)으로 기록하고 바로 돌려주며(APR-03 202), 실제 반영은 커밋된 뒤 별도 스레드가 합니다.
     * 배포 정의 저장소 커밋이 하나에 몇 초씩 걸려, 기다리면 승인 요청이 화면의 제한 시간을 넘기기 때문입니다.
     * 승인은 공개 요청 보안 검사(Trivy·거버넌스 RAG) 결과가 나온 뒤에만 받습니다(ERR-APR-03, [SecurityScanService.requireReviewResults], ADR 0047 결정 4).
     * Trivy가 실패 기준에 해당(`FAIL`)하면 승인하지 않고(ERR-APR-05), RAG가 `FAIL`인 것은 승인할 수 있습니다. 보완 요청은 결과와 관계없이 받습니다. 보완 요청은 바로 끝나므로 CHANGE_REQUIRED를 돌려줍니다.
     * 판정 결과는 요청자와 앱 담당자에게 플랫폼 알림으로 남기고, 커밋된 뒤 Teams·Outlook으로도 보냅니다([ReviewResultNotifier]). 승인은 반영을 마칠 때 알립니다.
     *
     * 앱 DB 전환이 없는 승인은 [ApprovalPublisher]가 반영합니다. 공용 데이터·Athena·오브젝트 스토리지 권한을 주고 심사한 release에
     * 데이터 설정을 적어 그 pod가 공개 계정으로 다시 뜨기를 기다린 뒤, 앱을 운영 중으로 바꾸고 공개 주소를 그 pod로 돌립니다(S15P31A406-564).
     * 새 pod가 뜨지 못하면 PROMOTION_FAILED, 그 밖에 반영하지 못하면 승인 대기로 되돌립니다. 데이터 권한 검사(ERR-DS-05)와 개발 주소의 release 확인(ERR-DEP-09)은 여기서 먼저 해 바로 거절합니다.
     * 공개할 release가 테스트 DB를 쓰면(요청에 「앱 전용 DB」가 빠짐) 아무것도 바꾸지 않고 ERR-ADB-14(409)입니다
     * ([DeployManifestService.requireNoTestDatabase], S15P31A406-511).
     *
     * 앱 DB를 쓰는 앱([AppDatabasePromoter.applies])의 승인은 [AppDatabasePromoter]가 공개 DB 복제·마이그레이션·재시작·주소 전환까지 합니다
     * ([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절). 실패하면 PROMOTION_FAILED와 실패 알림입니다.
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
        // 자기 요청은 처리하지 못합니다. 심사 중 담당자가 바뀌면 요청자가 아닌 새 담당자도 자기 앱이므로 막습니다(S15P31A406-549).
        if (request.requester.id == reviewer.id || app.owner.id == reviewer.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (!request.isPending) throw BusinessException(ErrorCode.APPROVAL_ALREADY_DECIDED)
        if (decision == ReviewDecision.APPROVE) securityScanService.requireReviewResults(request)
        if (decision == ReviewDecision.APPROVE) appCleanupGuard.requireNotInCleanup(app)

        val decidedAt = OffsetDateTime.now()
        if (decision == ReviewDecision.APPROVE) {
            if (appDatabasePromoter.applies(request)) {
                appDatabasePromoter.start(request, reviewer, comment, decidedAt)
            } else {
                deployManifestService.requireNoTestDatabase(app, request.imageName)
                dataLakeService.check(app, request.requestedDataSources)
                approvalPublisher.start(app, request, reviewer, comment, decidedAt)
            }
            return ReviewResultResponse.of(request)
        }
        request.decide(decision, reviewer, comment, decidedAt)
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
