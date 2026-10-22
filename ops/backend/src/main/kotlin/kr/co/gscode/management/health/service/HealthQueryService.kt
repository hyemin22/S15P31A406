package kr.co.gscode.management.health.service

import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.HealthState
import kr.co.gscode.management.health.dto.EnvironmentHealthResponse
import kr.co.gscode.management.health.dto.ServiceHealthResponse
import kr.co.gscode.management.health.repository.AppHealthRepository
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate

/**
 * 앱의 헬스를 조회합니다(OPS-02, 기능 명세서 0.4·9.1.4).
 * 헬스체크가 남긴 `app_health`를 읽고, 검사하지 않는 환경은 저장하지 않고 `NOT_APPLICABLE`로 계산합니다.
 */
@Service
@Transactional(readOnly = true)
class HealthQueryService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val appHealthRepository: AppHealthRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val clock: Clock,
) {
    /**
     * 앱의 환경별 헬스와 앱 단위 헬스를 조회한다.
     *
     * @param projectId 앱 ID
     * @return 환경별 헬스와 앱 단위 헬스
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 관리자·승인자·담당자가 아닐 때 (403, ERR-COMMON-03),
     *   앱이 없을 때 (404, ERR-PROJ-01)
     */
    fun serviceHealth(projectId: Long): ServiceHealthResponse {
        val member = currentMemberService.requireActive()
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (member.role !in VIEWER_ROLES && app.owner.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)

        val operation = lifecycleStateService.find(projectId, LocalDate.now(clock))?.currentOperation?.operation
        val checked = isChecked(app, operation)
        val stored = appHealthRepository.findAllByIdAppId(projectId).associateBy { it.env }
        val environments = deployedEnvs(app).map { env -> environmentHealth(env, stored[env], checked) }
        val baseline = environments.firstOrNull { it.env == AppEnv.PROD } ?: environments.firstOrNull()
        return ServiceHealthResponse(projectId, app.type, baseline?.health ?: HealthState.NOT_APPLICABLE, environments)
    }

    /**
     * 지금 헬스체크 대상인지 판단한다. [kr.co.gscode.management.health.repository.HealthCheckTargetRepository]의 대상 규칙과 같다.
     * 백엔드가 있는 앱이고, 가동 중이면서 진행 중 작업이 없거나 재시작·복구 작업 중이어야 한다.
     */
    private fun isChecked(
        app: App,
        operation: Operation?,
    ): Boolean {
        if (app.type !in BACKEND_TYPES) return false
        return (app.status in RUNNING_STATUSES && operation == null) || operation in STARTING_OPERATIONS
    }

    // PROD가 앱 단위 헬스의 기준 환경이라 먼저 둡니다.
    private fun deployedEnvs(app: App): List<AppEnv> =
        listOfNotNull(AppEnv.PROD.takeIf { app.deployImageName != null }, AppEnv.DEV.takeIf { app.developImageName != null })

    private fun environmentHealth(
        env: AppEnv,
        stored: AppHealth?,
        checked: Boolean,
    ): EnvironmentHealthResponse {
        val health =
            when {
                !checked -> HealthState.NOT_APPLICABLE
                // 배포 직후 첫 검사(최대 30초) 전이라 행이 없습니다. 헬스체크는 기동 중으로 시작합니다.
                stored == null -> HealthState.STARTING
                else -> HealthState.of(stored.health)
            }
        return EnvironmentHealthResponse(
            env = env,
            health = health,
            consecutiveFailures = stored?.consecutiveFailures ?: 0,
            lastCheckedAt = stored?.lastCheckedAt,
            lastHealthyAt = stored?.lastHealthyAt,
            changedAt = stored?.changedAt,
            startingUntil = stored?.startingUntil.takeIf { checked },
        )
    }

    private companion object {
        val VIEWER_ROLES = setOf(MemberRole.ADMIN, MemberRole.REVIEWER)
        val BACKEND_TYPES = setOf(AppType.FE_BE, AppType.FE_BE_DB)
        val RUNNING_STATUSES = setOf(AppStatus.DEVELOPING, AppStatus.OPERATING)
        val STARTING_OPERATIONS = setOf(Operation.RESTART, Operation.RESTORE)
    }
}
