package kr.co.gscode.deployment.publish.service

import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.deploy.service.DevAppDatabaseSettings
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.notification.service.PublishRequestNotifier
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.RagResult
import kr.co.gscode.deployment.publish.dto.AccessScopeRequest
import kr.co.gscode.deployment.publish.dto.PublishRequestResponse
import kr.co.gscode.deployment.publish.dto.ReleaseDeployRequest
import kr.co.gscode.deployment.publish.dto.ReleaseRequestedResponse
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.publish.repository.findPreviousApproval
import kr.co.gscode.deployment.rag.RagProperties
import kr.co.gscode.deployment.rollback.RollbackGuard
import kr.co.gscode.deployment.securityscan.PublishSecurityScanResponse
import kr.co.gscode.deployment.securityscan.SecurityScanState
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 공개 배포를 요청(공개 심사 요청)합니다. 심사 대상은 지금 개발 pod에 떠 있는 이미지이고, 승인되면 그 pod를 운영 pod로 승격합니다
 * (docs/wiki/02-architecture/adr/0011-promote-dev-pod-on-approval.md).
 */
@Service
@Transactional(readOnly = true)
class PublishRequestService(
    private val publishRequestRepository: PublishRequestRepository,
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val dataSourceRepository: DataSourceRepository,
    private val addresses: ServiceAddressProperties,
    private val appCleanupGuard: AppCleanupGuard,
    private val appDatabaseService: AppDatabaseService,
    private val devAppDatabaseSettings: DevAppDatabaseSettings,
    private val deployManifestService: DeployManifestService,
    private val rollbackGuard: RollbackGuard,
    private val publishRequestNotifier: PublishRequestNotifier,
    private val ragProperties: RagProperties,
) {
    /**
     * DEP-02. 소유자만 할 수 있고, 앱마다 승인 대기 요청은 하나뿐입니다(ERR-DEP-03).
     * 요청한 이미지가 지금 개발 환경에 배포된 이미지와 다르면 받지 않습니다(ERR-DEP-09). 화면을 연 뒤 다시 배포했거나, 아직 배포가 끝나지 않은 경우입니다.
     * 이미 공개된 이미지와 같은 버전도 받습니다. 코드는 같아도 공개 범위나 사용 데이터를 바꾸거나, 중지된 앱을 코드 변경 없이 다시 운영하려는 요청입니다
     * (S15P31A406-423). 승인하면 이미지·release는 그대로 두고 공개 범위·데이터 권한만 바꿉니다([kr.co.gscode.deployment.approval.service.ApprovalService.decide]).
     * 앱 행을 잠그고 확인하므로 같은 앱의 개발 배포 요청(DEP-01)이나 다른 공개 요청과 동시에 들어와도 규칙이 지켜집니다.
     * 운영 관리 정리 작업이 진행 중인 앱은 받지 않습니다(ERR-SVC-01, [AppCleanupGuard]). 중지를 마친 앱은 받습니다(S15P31A406-399).
     * 다만 확인용 주소의 release가 중지 때 멈춘 채면(중지 뒤 확인용 배포를 하지 않음) 심사할 화면이 없으므로 받지 않습니다(ERR-DEP-14).
     * 「앱 전용 DB」 데이터 소스가 든 요청은 승인 때 공개 DB를 새로 만들므로, 앱 DB 공간이 모자라면 요청을 저장하기 전에 거절합니다
     * (ERR-ADB-01, [ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 13절 1차 차단). 앱 DB 기능이 꺼진 서버는 보지 않습니다.
     * 앱 전용 DB를 켠 앱([DevAppDatabaseSettings.isOn])은 요청에 「앱 전용 DB」가 없어도 넣습니다(S15P31A406-511).
     * 공개 범위는 요청마다 새로 고르고, 사내 전체·부서·사용자 중 하나 이상이 있어야 합니다([resolveAccessScope], S15P31A406-418).
     * 저장하면 관리자에게 알립니다. 중단된 앱이면 「복구 요청」으로 알립니다([PublishRequestNotifier], S15P31A406-444).
     *
     * [ragResult]는 요청 전에 한 기획서 보안 검사 결과([kr.co.gscode.deployment.rag.PublishSecurityCheck])이고, `FAIL`이어도 요청과 함께
     * 남겨 승인자가 봅니다(ADR 0047 결정 3). RAG가 켜져 있는데 결과가 없으면(검사한 뒤 심사 중인 요청이 취소된 경우 등) 판정 없이 심사로
     * 넘기지 않도록 ERR-RAG-06으로 거절합니다. Trivy 결과는 비운 채(검사 중) 저장하고, 커밋된 뒤 보안 검사 Job을 실행합니다
     * ([kr.co.gscode.deployment.securityscan.SecurityScanService.dispatch]).
     */
    @Transactional
    fun request(
        memberId: Long,
        projectId: Long,
        request: ReleaseDeployRequest,
        ragResult: RagResult? = null,
    ): ReleaseRequestedResponse {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val requester =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != requester.id) throw BusinessException(ErrorCode.FORBIDDEN)
        appCleanupGuard.requireNotInCleanup(app)
        if (publishRequestRepository.existsByAppIdAndStatusIn(projectId, PublishRequestStatus.IN_REVIEW)) {
            throw BusinessException(ErrorCode.DEPLOYMENT_ALREADY_IN_PROGRESS)
        }
        rollbackGuard.requireNotRollingBack(projectId)
        val imageName = checkNotNull(request.imageName).trim()
        if (app.developImageName != imageName) throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        if (app.status == AppStatus.STOPPED && !deployManifestService.isDevRunning(app)) {
            throw BusinessException(ErrorCode.STOPPED_APP_NOT_REDEPLOYED)
        }

        val dataSourceIds = request.dataSourceIds.distinct()
        val requested = dataSourceRepository.findAllById(dataSourceIds)
        if (requested.size != dataSourceIds.size) throw BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)
        // 앱 전용 DB를 켠 앱의 심사 pod는 테스트 DB를 씁니다. 빠뜨리면 승인이 공개 DB 전환 없이 테스트 DB째 공개하므로 채웁니다(S15P31A406-511).
        val appDatabaseSource = devAppDatabaseSettings.appDatabaseSource(app)?.takeIf { source -> requested.none { it.id == source.id } }
        val dataSources = requested + listOfNotNull(appDatabaseSource)
        val accessScope = resolveAccessScope(checkNotNull(request.accessScope))
        if (appDatabaseService.isEnabled && app.type == AppType.FE_BE && dataSources.any(DevAppDatabaseSettings::isAppDatabaseSource)) {
            appDatabaseService.checkCapacity()
        }
        if (ragProperties.enabled && ragResult == null) throw BusinessException(ErrorCode.SECURITY_CHECK_UNAVAILABLE)

        val publishRequest =
            PublishRequest(
                app = app,
                requester = requester,
                imageName = imageName,
                changeLog = checkNotNull(request.changeLog).trim(),
                accessCompanyWide = accessScope.companyWide,
            )
        dataSources.forEach(publishRequest::addDataSource)
        publishRequest.accessDepartments.addAll(accessScope.departments)
        publishRequest.accessMembers.addAll(accessScope.members)
        ragResult?.let(publishRequest::recordRagResult)
        val saved =
            try {
                publishRequestRepository.saveAndFlush(publishRequest)
            } catch (e: DataIntegrityViolationException) {
                throw pendingDuplicateError(e)
            }
        publishRequestNotifier.notifyRequested(saved)
        return ReleaseRequestedResponse.of(saved)
    }

    /**
     * DEP-14 공개 배포 요청 상세. 요청 현황 화면과 MCP가 상태·승인자 의견을 볼 때 씁니다.
     * 변경 내역·사용 데이터·공개 범위·승인자 의견·기획서 보안 검사 결과가 들어 있으므로 요청자, 지금 앱 담당 현업자, 승인자, 관리자만 봅니다.
     * 그 밖의 회원은 ERR-COMMON-03(403)입니다(S15P31A406-516). 없는 요청은 권한보다 먼저 ERR-DEP-01입니다.
     */
    fun get(
        memberId: Long,
        publishRequestId: Long,
    ): PublishRequestResponse {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val request =
            publishRequestRepository.findByIdOrNull(publishRequestId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (!canView(member, request)) throw BusinessException(ErrorCode.FORBIDDEN)
        return toResponse(request)
    }

    /** 공개 요청 상세(DEP-14)와 Trivy 검사 결과(DEP-18)를 볼 수 있는지입니다. 둘은 같은 기준을 씁니다. */
    private fun canView(
        member: Member,
        request: PublishRequest,
    ): Boolean =
        member.role in VIEWER_ROLES ||
            request.requester.id == member.id ||
            request.app.owner.id == member.id

    /**
     * DEP-18 공개 요청의 Trivy 검사 결과. 공개 요청 때 다시 돌려 DB에 남긴 결과(`publish_request.trivy_result`, ADR 0047 결정 2)를 줍니다.
     * 취약점 목록은 앱의 약점이므로 요청자, 앱 담당 현업자, 승인자, 관리자만 봅니다(ERR-COMMON-03).
     * 결과가 없으면 심사 중일 때는 검사 중, 끝난 요청은 검사하지 않음(이 기능 전의 요청이거나 결과가 오기 전에 끝남)입니다.
     * Jenkins 빌드 주소는 현업자에게 보여 주지 않으므로 뺍니다.
     */
    fun securityScan(
        memberId: Long,
        publishRequestId: Long,
    ): PublishSecurityScanResponse {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val request =
            publishRequestRepository.findByIdOrNull(publishRequestId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (!canView(member, request)) throw BusinessException(ErrorCode.FORBIDDEN)
        val result = request.trivyResult
        val state =
            when {
                result != null -> SecurityScanState.DONE
                request.isPending -> SecurityScanState.RUNNING
                else -> SecurityScanState.NOT_RUN
            }
        return PublishSecurityScanResponse(
            publishRequestId = checkNotNull(request.id),
            projectId = checkNotNull(request.app.id),
            requestStatus = request.status,
            state = state,
            result = result?.copy(buildUrl = null),
        )
    }

    /**
     * DEP-05 요청자가 승인 전인 공개 배포 요청을 취소합니다. 사유는 받지 않습니다. 취소하면 승인 대기 목록에서 빠지고 이력에는 취소로 남으며,
     * 그 앱은 다시 개발 배포를 하거나 새로 공개 요청을 할 수 있습니다.
     * 요청 행을 잠그고 확인하므로 승인자의 판정(APR-03~05)과 동시에 들어와도 둘 중 하나만 반영됩니다(ERR-DEP-05 또는 ERR-APR-01).
     */
    @Transactional
    fun cancel(
        memberId: Long,
        publishRequestId: Long,
    ): PublishRequestResponse {
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val request =
            publishRequestRepository.findByIdForUpdate(publishRequestId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (request.requester.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (!request.isPending) throw BusinessException(ErrorCode.PUBLISH_REQUEST_NOT_CANCELABLE)

        request.cancel()
        return toResponse(request)
    }

    /**
     * 공개 범위를 다듬고 확인합니다. 부서는 앞뒤 공백과 중복을 지우고, 사용자는 중복을 지웁니다.
     * 하나도 고르지 않았거나, 부서 이름이 비었거나 100자를 넘거나 50개를 넘거나 활동 중인 회원이 없는 부서이거나, 사용자가 200명을 넘거나 활동 중인 회원이 아니면
     * 400 `error.fields`(`accessScope`, `accessScope.departments`, `accessScope.memberIds`)입니다.
     */
    private fun resolveAccessScope(scope: AccessScopeRequest): ResolvedAccessScope {
        val departments = scope.departments.map { it.trim() }.distinct()
        val memberIds = scope.memberIds.distinct()
        if (!scope.companyWide && departments.isEmpty() && memberIds.isEmpty()) {
            throw invalidAccessScope(ACCESS_SCOPE, "공개 범위를 하나 이상 고르세요.")
        }
        if (departments.size > MAX_ACCESS_DEPARTMENTS) {
            throw invalidAccessScope(ACCESS_DEPARTMENTS, "부서는 ${MAX_ACCESS_DEPARTMENTS}개까지 고를 수 있습니다.")
        }
        if (departments.any { it.isEmpty() || it.length > MAX_DEPARTMENT_LENGTH }) {
            throw invalidAccessScope(ACCESS_DEPARTMENTS, "부서 이름은 1~${MAX_DEPARTMENT_LENGTH}자여야 합니다.")
        }
        if (memberIds.size > MAX_ACCESS_MEMBERS) {
            throw invalidAccessScope(ACCESS_MEMBER_IDS, "사용자는 ${MAX_ACCESS_MEMBERS}명까지 고를 수 있습니다.")
        }
        if (departments.isNotEmpty()) {
            val known = memberRepository.findDepartments(departments, MemberStatus.ACTIVE).toSet()
            val unknown = departments.filterNot { it in known }
            if (unknown.isNotEmpty()) {
                throw invalidAccessScope(ACCESS_DEPARTMENTS, "활동 중인 회원이 없는 부서입니다: ${unknown.joinToString()}")
            }
        }
        val members = if (memberIds.isEmpty()) emptyList() else memberRepository.findAllById(memberIds).filter { it.isActive }
        if (members.size != memberIds.size) {
            val found = members.map { it.id }.toSet()
            throw invalidAccessScope(ACCESS_MEMBER_IDS, "활동 중인 회원이 아닙니다: ${memberIds.filterNot { it in found }.joinToString()}")
        }
        return ResolvedAccessScope(scope.companyWide, departments, members)
    }

    private fun invalidAccessScope(
        field: String,
        reason: String,
    ) = BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError(field, reason)))

    private data class ResolvedAccessScope(
        val companyWide: Boolean,
        val departments: List<String>,
        val members: List<Member>,
    )

    private fun toResponse(request: PublishRequest) =
        PublishRequestResponse.of(request, publishRequestRepository.findPreviousApproval(request), addresses)

    /** 앱 행을 잠가 먼저 막지만, 그래도 승인 대기 요청이 겹치면 DB의 부분 UNIQUE 제약 위반을 409로 바꿉니다. */
    private fun pendingDuplicateError(e: DataIntegrityViolationException): Exception {
        val constraint =
            generateSequence<Throwable>(e) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName
        return when (constraint) {
            "uk_publish_request_app_pending" -> BusinessException(ErrorCode.DEPLOYMENT_ALREADY_IN_PROGRESS)
            // 확인한 뒤 관리자가 고른 데이터 소스를 삭제한 경우입니다.
            "fk_prds_ds" -> BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)
            else -> e
        }
    }

    private companion object {
        const val ACCESS_SCOPE = "accessScope"
        const val ACCESS_DEPARTMENTS = "accessScope.departments"
        const val ACCESS_MEMBER_IDS = "accessScope.memberIds"
        const val MAX_ACCESS_DEPARTMENTS = 50
        const val MAX_ACCESS_MEMBERS = 200

        /** 요청자·담당 현업자가 아니어도 공개 요청 상세(DEP-14)·Trivy 검사 결과(DEP-18)를 볼 수 있는 역할입니다. 승인 상세(APR-02)를 볼 수 있는 역할과 같습니다. */
        val VIEWER_ROLES = setOf(MemberRole.REVIEWER, MemberRole.ADMIN)

        /** `member.department`·`publish_request_access_department.department`의 길이(varchar(100))입니다. */
        const val MAX_DEPARTMENT_LENGTH = 100
    }
}
