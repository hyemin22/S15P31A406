package kr.co.gscode.deployment.rollback

import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.manifest.Artifact
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.project.service.AppCleanupGuard
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/** 롤백을 시작했습니다. 요청 트랜잭션이 커밋된 뒤 [ReleaseRollbacker]가 별도 스레드에서 진행합니다. */
data class RollbackStarted(
    val rollbackId: Long,
)

/**
 * 공개 버전 롤백(DEP-12 버전 목록, DEP-13 롤백, S15P31A406-56·351)입니다. 운영 중인 앱의 공개 주소를 이전에 승인된 버전으로 되돌립니다.
 * 이전 공개 release는 승인 때 지웠으므로, 되돌릴 산출물로 release를 새로 만들어 띄운 뒤 공개 주소를 바꿉니다([ADR 0014](docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)).
 *
 * - **버전**은 승인된(APPROVED) 공개 요청의 산출물입니다. 같은 산출물을 다시 승인한 요청은 가장 최근 것 하나로 보고, 지금 공개 버전을 뺀 최근 [MAX_VERSIONS]개를 보여 줍니다.
 * - **앱 DB를 쓰는 앱**(공개 DB가 있음)은 그 버전이 쓰던 공개 DB 백업으로 되돌립니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절 「롤백」).
 *   이전 이미지는 이전 스키마만 알기 때문입니다. 백업이 남은([BACKUP_RETENTION] 이내) 버전만 고를 수 있고, 그 버전이 교체된 뒤 들어온 데이터는 사라집니다.
 *   지금 공개 DB는 지우기 전에 S3에 백업합니다.
 * - 데이터 소스 권한과 공개 범위는 가장 최근 승인 그대로 둡니다.
 * - 담당 현업자와 관리자가 할 수 있습니다. 포털 확인 창과 MCP 도구(사용자 동의 후)로 받습니다. 앱 DB를 쓰는 앱은 데이터가 사라지므로
 *   요청에 「데이터가 사라짐」 확인(`confirmDataLoss`)이 있어야 합니다.
 */
@Service
class RollbackService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val publishRequestRepository: PublishRequestRepository,
    private val rollbackRepository: AppRollbackRepository,
    private val appDatabaseService: AppDatabaseService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val appCleanupGuard: AppCleanupGuard,
    private val eventPublisher: ApplicationEventPublisher,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * DEP-12 버전 목록입니다. 되돌릴 수 있는 버전과 가장 최근 롤백(진행 상황)을 함께 줍니다.
     *
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 담당 현업자·관리자가 아닐 때 (403, ERR-AUTH-02)
     */
    @Transactional(readOnly = true)
    fun versions(
        memberId: Long,
        projectId: Long,
    ): RollbackVersionsResponse {
        val app =
            appRepository.findById(projectId).orElse(null)?.takeUnless { it.isDisposed }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        requireOwnerOrAdmin(memberId, app)
        val appDatabase = usesDatabase(app)
        return RollbackVersionsResponse(
            projectId = projectId,
            currentImageName = app.deployImageName,
            appDatabase = appDatabase,
            blockedReason = blockedReason(app, appDatabase),
            versions = candidates(app, appDatabase),
            rollback = rollbackRepository.findLatest(projectId)?.let(RollbackResponse::of),
        )
    }

    /**
     * DEP-13 롤백을 시작합니다(202). 앱 행을 잠그고 되돌릴 수 있는지 확인한 뒤 롤백을 기록하고, 커밋된 뒤 [ReleaseRollbacker]가 진행합니다.
     * 앱 DB를 쓰는 앱은 앱 DB 공간을 먼저 확인합니다(ERR-ADB-01, ADR 0035 13절 1차 차단).
     *
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 담당 현업자·관리자가 아닐 때 (403, ERR-AUTH-02),
     * 운영 관리 정리 작업 중일 때 (409, ERR-SVC-01), 롤백이 진행 중일 때 (409, ERR-DEP-17), 운영 중이 아니거나 공개 심사·확인용 배포가 진행 중일 때
     * (409, ERR-DEP-18), 되돌릴 수 없는 버전일 때 (409, ERR-DEP-19), 앱 DB 기능이 꺼졌을 때 (503, ERR-ADB-11), 앱 DB 공간이 모자랄 때 (409, ERR-ADB-01)
     */
    @Transactional
    fun start(
        memberId: Long,
        projectId: Long,
        targetVersion: Long,
        confirmDataLoss: Boolean = false,
    ): RollbackResponse {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        requireOwnerOrAdmin(memberId, app)
        appCleanupGuard.requireNotInCleanup(app)
        if (rollbackRepository.existsInProgress(projectId)) throw BusinessException(ErrorCode.ROLLBACK_IN_PROGRESS)
        val appDatabase = usesDatabase(app)
        if (blockedReason(app, appDatabase) != null) {
            if (appDatabase && !appDatabaseService.isEnabled) throw BusinessException(ErrorCode.APP_DB_NOT_READY)
            throw BusinessException(ErrorCode.ROLLBACK_NOT_ALLOWED)
        }
        val version =
            candidates(app, appDatabase).firstOrNull { it.publishRequestId == targetVersion && it.available }
                ?: throw BusinessException(ErrorCode.ROLLBACK_VERSION_UNAVAILABLE)
        if (appDatabase && !confirmDataLoss) {
            val field = ErrorResponse.FieldError("confirmDataLoss", MESSAGE_CONFIRM_DATA_LOSS)
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(field))
        }
        val backupKey =
            if (appDatabase) {
                appDatabaseService.checkCapacity()
                checkNotNull(rollbackRepository.latestBackup(projectId, version.imageName, backupSince())).backupKey
            } else {
                null
            }
        val rollback =
            rollbackRepository.insert(
                appId = projectId,
                requesterId = memberId,
                publishRequestId = version.publishRequestId,
                imageName = version.imageName,
                fromImageName = checkNotNull(app.deployImageName),
                deploymentId = DeploymentId.create(projectId).value,
                backupKey = backupKey,
                step = if (appDatabase) RollbackStep.RESERVE_SPACE else RollbackStep.DEPLOY,
            )
        eventPublisher.publishEvent(RollbackStarted(rollback.id))
        log.info(
            "롤백을 시작합니다. projectId={} rollbackId={} from={} to={} restoresDatabase={}",
            projectId,
            rollback.id,
            rollback.fromImageName,
            rollback.imageName,
            appDatabase,
        )
        return RollbackResponse.of(rollback)
    }

    /** 공개 DB가 있는 앱입니다. 되돌리면 그 버전이 쓰던 DB 백업을 복원합니다. */
    private fun usesDatabase(app: App): Boolean = appDatabaseRepository.findActive(checkNotNull(app.id), AppDbEnv.PROD) != null

    /** 지금 어느 버전으로도 되돌릴 수 없는 까닭입니다. 되돌릴 수 있으면 null입니다. */
    private fun blockedReason(
        app: App,
        appDatabase: Boolean,
    ): String? {
        val appId = checkNotNull(app.id)
        return when {
            app.status != AppStatus.OPERATING || app.deployImageName == null -> "운영 중인 앱만 되돌릴 수 있습니다."
            rollbackRepository.existsInProgress(appId) -> "이전 버전으로 되돌리는 중입니다."
            publishRequestRepository.existsByAppIdAndStatusIn(appId, PublishRequestStatus.IN_REVIEW) ->
                "공개 심사 중에는 되돌릴 수 없습니다. 심사가 끝나거나 요청을 회수한 뒤 되돌려 주세요."
            app.developDeployStatus?.inProgress == true -> "확인용 배포가 끝난 뒤 되돌릴 수 있습니다."
            appCleanupGuard.isInCleanup(app) -> "운영 관리 정리 작업 중에는 되돌릴 수 없습니다."
            appDatabase && !appDatabaseService.isEnabled -> ErrorCode.APP_DB_NOT_READY.message
            else -> null
        }
    }

    /** 지금 공개 버전을 뺀 최근 승인 버전과 되돌릴 수 있는지입니다. */
    private fun candidates(
        app: App,
        appDatabase: Boolean,
    ): List<RollbackVersionResponse> {
        val appId = checkNotNull(app.id)
        val since = backupSince()
        return rollbackRepository
            .approvedVersions(appId)
            .distinctBy { it.imageName }
            .filter { it.imageName != app.deployImageName }
            .take(MAX_VERSIONS)
            .map { version ->
                val backup = if (appDatabase) rollbackRepository.latestBackup(appId, version.imageName, since) else null
                val reason =
                    when {
                        Artifact.parse(version.imageName) == null -> "산출물이 digest로 고정되지 않아 되돌릴 수 없습니다."
                        appDatabase && backup == null ->
                            "이 버전이 쓰던 앱 DB 백업이 없습니다. 백업은 ${BACKUP_RETENTION.toDays()}일 동안 보관하고, 앱 DB를 쓰기 전 버전에는 없습니다."
                        else -> null
                    }
                RollbackVersionResponse(
                    publishRequestId = version.publishRequestId,
                    imageName = version.imageName,
                    changeLog = version.changeLog,
                    approvedAt = version.approvedAt,
                    available = reason == null,
                    unavailableReason = reason,
                    backupCreatedAt = backup?.createdAt,
                    backupExpiresAt = backup?.createdAt?.plus(BACKUP_RETENTION),
                )
            }
    }

    private fun backupSince(): OffsetDateTime = OffsetDateTime.now(clock).minus(BACKUP_RETENTION)

    private fun requireOwnerOrAdmin(
        memberId: Long,
        app: App,
    ) {
        val member =
            memberRepository.findById(memberId).orElse(null)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    companion object {
        /** 되돌릴 수 있는 버전 수(지금 공개 버전 제외)입니다. */
        const val MAX_VERSIONS = 5

        /** 이전 공개 DB 백업을 보관하는 기간입니다. 운영 관리 버킷 수명 주기(만든 날 + 90일, ADR 0033)와 같습니다. */
        val BACKUP_RETENTION: Duration = Duration.ofDays(90)

        const val MESSAGE_CONFIRM_DATA_LOSS = "앱 DB를 쓰는 앱은 그 버전의 백업 뒤에 쌓인 데이터가 사라집니다. 사용자가 동의했으면 true로 보내 주세요."
    }
}
