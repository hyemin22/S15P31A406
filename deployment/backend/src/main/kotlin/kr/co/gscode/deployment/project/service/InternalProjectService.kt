package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.gitlab.GitLabAccessLevel
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.global.config.AccessCacheNotifications
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.dto.DeployEnvironmentResponse
import kr.co.gscode.deployment.project.dto.DeployInfoResponse
import kr.co.gscode.deployment.project.dto.DevReleaseRevertResponse
import kr.co.gscode.deployment.project.dto.ResourceLimitsResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.rollback.RollbackGuard
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 운영 관리(ops)가 서비스 토큰으로 부르는 내부 API입니다(S15P31A406-237, 운영 관리 API 명세 "다른 모듈에 필요한 API").
 * 사용자 API와 달리 요청한 회원이 없고, 인증은 보안 설정의 `/internal` 아래 경로의 체인이 합니다.
 */
@Service
class InternalProjectService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val gitLabClient: GitLabClient,
    private val accessCache: AccessCacheNotifications,
    private val resourceLimits: AppResourceLimitsProperties,
    private val deployManifestService: DeployManifestService,
    private val appResourceService: AppResourceService,
    private val appCleanupGuard: AppCleanupGuard,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val rollbackGuard: RollbackGuard,
    private val sharedData: kr.co.gscode.deployment.shareddata.SharedDataService,
    private val dataLake: kr.co.gscode.deployment.datalake.DataLakeService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 앱들의 배포 정보(마지막 배포 시각, 리소스 상한)를 한 번에 돌려줍니다. 운영 관리 앱 목록 한 페이지와 앱 상세가 부릅니다.
     * DB만 읽으므로 앱 수와 관계없이 쿼리 두 번입니다.
     *
     * @param projectIds 앱 ID
     * @return 있는 앱만, 앱 ID 순서. 운영 배포 시각은 마지막 공개 승인 시각이고, 개발 배포 시각은 기록하지 않아 null입니다
     */
    @Transactional(readOnly = true)
    fun deployInfo(projectIds: Collection<Long>): List<DeployInfoResponse> {
        val apps = appRepository.findAllById(projectIds.toSet()).sortedBy { it.id }
        if (apps.isEmpty()) return emptyList()
        val releasedAt =
            publishRequestRepository
                .findLatestClosedAtByStatus(apps.map { checkNotNull(it.id) }, PublishRequestStatus.APPROVED)
                .associate { it.appId to it.closedAt }
        return apps.map { app ->
            val appId = checkNotNull(app.id)
            DeployInfoResponse(
                projectId = appId,
                environments =
                    buildList {
                        if (app.deployImageName != null) add(DeployEnvironmentResponse(PROD, releasedAt[appId]))
                        if (app.developImageName != null) add(DeployEnvironmentResponse(DEV, null))
                    },
                limits = limitsOf(app),
            )
        }
    }

    /**
     * 담당 현업자를 바꾸고 새 담당자를 GitLab 저장소에 초대합니다(PROJ-06 내부용, 운영 관리 OPS-12가 부름).
     * 앱 행을 잠그고 바꿉니다(운영 관리는 이 호출 동안 자기 잠금을 풉니다). 이미 그 담당자면 아무것도 하지 않습니다(멱등).
     * 이전 담당자의 저장소 권한 회수는 후속입니다([ADR 0018](docs/wiki/02-architecture/adr/0018-platform-owned-gitlab-repository.md)).
     * GitLab 초대가 실패하면 담당자를 바꾸지 않고 ERR-COMMON-07(502)이므로, 다시 요청하면 됩니다.
     *
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01), 회원이 없거나 퇴사했을 때 (400, ERR-COMMON-01, fields: ownerId)
     */
    @Transactional
    fun changeOwner(
        projectId: Long,
        ownerId: Long,
    ) {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member = memberRepository.findByIdOrNull(ownerId)
        val reason =
            when {
                member == null -> "없는 회원입니다."
                !member.isActive -> "퇴사한 회원은 담당자로 정할 수 없습니다."
                else -> null
            }
        if (reason != null) throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("ownerId", reason)))
        if (app.owner.id == ownerId) return
        val newOwner = checkNotNull(member)
        // 초대를 먼저 해, 초대가 실패하면 담당자를 바꾸지 않습니다. 초대는 이미 회원이면 무시하므로 다시 요청해도 안전합니다.
        app.repoUrl?.let { gitLabClient.inviteMember(it, newOwner.email, GitLabAccessLevel.DEVELOPER) }
        app.owner = newOwner
        // 인증 서버가 개발 앱 접근을 담당자로 판단하므로 캐시를 새로 읽게 합니다.
        accessCache.appsChanged()
    }

    /**
     * 환경 주소가 가리키는 release의 pod를 멈추거나 다시 켭니다(운영 관리 중지 6단계·재시작). 앱 행을 잠그고 배포 정의에 커밋합니다.
     * 정적 앱이나 주소가 없는 환경은 할 일이 없어 성공합니다. 이미 그 상태면 커밋하지 않습니다(멱등).
     * 확인용 주소를 다시 켤 때는 마지막으로 정상 기동한 release로 띄우고, 다른 release로 바꿨으면 앱의 개발 배포 이미지도 그 release의 것으로 맞춥니다(S15P31A406-398).
     *
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01), 확인용 주소에 띄울 정상 release가 없을 때 (409, ERR-DEP-13),
     * 배포 정의 커밋이 실패했을 때 (502, ERR-COMMON-07)
     */
    @Transactional
    fun setExecution(
        projectId: Long,
        env: RouteEnv,
        running: Boolean,
        operationId: Long? = null,
    ) {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (!appRepository.matchesLifecycleOperation(projectId, operationId)) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
        rollbackGuard.requireNotRollingBack(projectId)
        if (running && env == RouteEnv.PROD) {
            val granted = app.dataSources.filter { it.grantedAt != null }.map { it.dataSource }
            sharedData.prepare(app, granted)
            dataLake.prepare(app, granted)
        }
        deployManifestService.setRunning(app, env, running)?.reference?.let {
            app.developImageName = it
            accessCache.appsChanged()
        }
    }

    /**
     * 운영 관리 「실패한 release 정리」(S15P31A406-399): 확인용 주소가 실패한 release를 가리키면 배포 정의를 마지막으로 정상 기동한 release로 되돌리고,
     * 앱의 개발 배포 이미지도 그 release의 것으로 맞춥니다([DeployManifestService.revertDevRelease]). 앱 행을 잠그고 배포 정의에 커밋합니다.
     * 되돌린 release를 띄우면 그 release의 테스트 DB가 지금 쓰이는(`ACTIVE`) DB여야 합니다. 중지된 앱처럼 멈춘 채 되돌리면 재시작의 DB 복원이 되살립니다.
     *
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01), 운영 관리 작업이 진행 중일 때 (409, ERR-SVC-01),
     * 공개 심사 중일 때 (409, ERR-DEP-08), 확인용 배포가 진행 중일 때 (409, ERR-DEP-03), 정상 release가 없을 때 (409, ERR-DEP-13),
     * 이미 정상 release를 가리키거나 되돌릴 확인용 주소가 없을 때 (409, ERR-DEP-15), 되돌린 release의 테스트 DB가 없을 때 (409, ERR-DEP-16),
     * 배포 정의 저장소를 읽거나 커밋하지 못했을 때 (502, ERR-COMMON-07)
     */
    @Transactional
    fun revertDevRelease(projectId: Long): DevReleaseRevertResponse {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        appCleanupGuard.requireNoRunningOperation(app)
        if (publishRequestRepository.existsByAppIdAndStatusIn(projectId, PublishRequestStatus.IN_REVIEW)) {
            throw BusinessException(ErrorCode.DEV_DEPLOY_BLOCKED_BY_REVIEW)
        }
        if (app.developDeployStatus?.inProgress == true) throw BusinessException(ErrorCode.DEPLOYMENT_ALREADY_IN_PROGRESS)
        rollbackGuard.requireNotRollingBack(projectId)
        val revert =
            deployManifestService.revertDevRelease(app) { database ->
                appDatabaseRepository.findByName(projectId, database.name)?.status == AppDatabaseStatus.ACTIVE
            } ?: throw BusinessException(ErrorCode.DEV_RELEASE_ALREADY_HEALTHY)
        revert.manifest.reference?.let { app.developImageName = it }
        accessCache.appsChanged()
        log.info("확인용 주소의 실패한 release를 정리했습니다. projectId={} from={} to={}", projectId, revert.revertedFrom, revert.manifest.release)
        return DevReleaseRevertResponse(revert.revertedFrom, revert.manifest.release)
    }

    /**
     * 앱의 실행 자원(개발·운영 pod와 주소, 정적 앱 파일, 앱 환경 변수)을 지웁니다(운영 관리 최종 정리). 프로젝트 삭제(PROJ-09)와 같은 [AppResourceService]를 씁니다.
     * 운영 관리는 비활성(`DISPOSED`) 앱의 백업 삭제일에 부르므로 비활성 앱도 지웁니다.
     * 두 환경을 한 번에 지우고, 이미 지웠으면 그대로 성공합니다(멱등). 앱 데이터·이미지·저장소는 남깁니다.
     *
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 지우다 실패했을 때 (502, ERR-COMMON-07)
     */
    @Transactional
    fun deleteResources(projectId: Long) {
        val app = appRepository.findAnyStatusByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        appResourceService.removeResources(app)
    }

    /**
     * 승인 대기 중인 공개 요청을 취소(`CANCELED`)로 끝냅니다(운영 관리 중지 2단계). 심사 판정이 아니라 승인자는 남기지 않습니다.
     * 승인 대기 요청이 없으면 아무것도 하지 않습니다(멱등). 사유와 수행자는 로그로 남깁니다.
     * 앱 DB 공개 승인 전환 중(PROMOTING)이면 되돌릴 수 없으므로 ERR-ADB-12(409)로 거절합니다. 운영 관리는 다음 날 다시 시도합니다(ADR 0035).
     *
     * @param actorId 중지를 시작한 관리자. 시스템이면 null
     * @throws BusinessException 앱이 없거나 폐기됐을 때 (404, ERR-PROJ-01)
     */
    @Transactional
    fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
        operationId: Long? = null,
    ) {
        appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (!appRepository.matchesLifecycleOperation(projectId, operationId)) throw BusinessException(ErrorCode.APP_IN_CLEANUP)
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PROMOTING)) {
            throw BusinessException(ErrorCode.APP_DB_PROMOTION_IN_PROGRESS)
        }
        val pending = publishRequestRepository.findFirstByAppIdAndStatus(projectId, PublishRequestStatus.PENDING) ?: return
        pending.cancel()
        log.info(
            "앱 중지로 승인 대기 요청을 취소했습니다. projectId={}, publishRequestId={}, actorId={}, reason={}",
            projectId,
            pending.id,
            actorId,
            reason,
        )
    }

    /** 앱마다 상한을 저장하지 않으므로 앱 차트 기본값을 줍니다. 상한을 두는 것은 백엔드 컨테이너(`gscode.yaml`의 `resources`)뿐입니다. */
    private fun limitsOf(app: App): ResourceLimitsResponse? =
        if (app.type == AppType.FE_BE || app.type == AppType.FE_BE_DB) {
            ResourceLimitsResponse(resourceLimits.cpuMillicores, resourceLimits.memoryMiB)
        } else {
            null
        }

    private companion object {
        const val PROD = "PROD"
        const val DEV = "DEV"
    }
}
