package kr.co.gscode.management.service.service

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.management.app.client.DeploymentInfoClient
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.HealthState
import kr.co.gscode.management.health.repository.AppHealthRepository
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.dto.ActorResponse
import kr.co.gscode.management.lifecycle.dto.CurrentOperationResponse
import kr.co.gscode.management.lifecycle.dto.OwnerResponse
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.service.domain.ServiceFilter
import kr.co.gscode.management.service.domain.ServiceRow
import kr.co.gscode.management.service.dto.BackupResponse
import kr.co.gscode.management.service.dto.EnvironmentDetailResponse
import kr.co.gscode.management.service.dto.EnvironmentSummaryResponse
import kr.co.gscode.management.service.dto.InactiveResponse
import kr.co.gscode.management.service.dto.LastOperationResponse
import kr.co.gscode.management.service.dto.LifecycleBoxResponse
import kr.co.gscode.management.service.dto.ServiceDetailResponse
import kr.co.gscode.management.service.dto.ServiceListItem
import kr.co.gscode.management.service.dto.ServiceSummaryResponse
import kr.co.gscode.management.service.dto.TemplateResponse
import kr.co.gscode.management.service.repository.ServiceQueryRepository
import kr.co.gscode.management.usage.service.AccessSyncService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 운영 현황 요약(OPS-09)·앱 목록(OPS-01)·앱 상세(OPS-10)를 조회합니다(기능 명세서 9.1.1~9.1.3). 관리자와 승인자가 봅니다.
 * 비활성·심사 중·진행 중 작업·정리 박스는 정리(B)의 파생 상태를, 헬스는 `app_health`와 DB 함수 `ops_app_health`를 씁니다.
 */
@Service
@Transactional(readOnly = true)
class ServiceQueryService(
    private val currentMemberService: CurrentMemberService,
    private val serviceQueryRepository: ServiceQueryRepository,
    private val lifecycleStateService: LifecycleStateService,
    private val accessSyncService: AccessSyncService,
    private val appRepository: AppRepository,
    private val appHealthRepository: AppHealthRepository,
    private val memberRepository: MemberRepository,
    private val serviceUrlProperties: ServiceUrlProperties,
    private val deploymentInfoClient: DeploymentInfoClient,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 운영 현황 요약 카드의 앱 수와 자동 정리 중단 여부를 조회한다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03). 토큰이 관리자여도 DB의 지금 역할이 관리자가 아니면 거절
     */
    fun summary(): ServiceSummaryResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        val today = LocalDate.now(clock)
        val stages = lifecycleStateService.countStages(today)
        val health = serviceQueryRepository.countHealth()
        return ServiceSummaryResponse(
            total = stages.total,
            running = ServiceSummaryResponse.Running(stages.running, stages.runningReviewing),
            unhealthy = ServiceSummaryResponse.Unhealthy(health.unhealthy, health.unknown),
            inactive = stages.inactive,
            stopped = ServiceSummaryResponse.Stopped(stages.stopped + stages.archived, stages.stopped, stages.archived),
            lifecycleHalted = lifecycleHalted(today),
            checkedAt = OffsetDateTime.now(clock),
        )
    }

    /**
     * 필터에 맞는 앱을 한 페이지 조회한다. 부서는 담당 회원의 저장된 부서로 거른다.
     *
     * @param department 담당 회원의 부서 이름
     * @param page 1부터 시작하는 페이지 번호
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03). 토큰이 관리자여도 DB의 지금 역할이 관리자가 아니면 거절
     */
    fun list(
        filter: ServiceFilter,
        department: String?,
        page: Int,
        size: Int,
    ): PageResponse<ServiceListItem> {
        currentMemberService.requireRole(MemberRole.ADMIN)
        val today = LocalDate.now(clock)
        val rows = serviceQueryRepository.findPage(filter, today, (page - 1).toLong() * size, size, department)
        val ids = rows.map { it.appId }
        val states = lifecycleStateService.findAll(ids, today)
        val stored = appHealthRepository.findAllByIdAppIdIn(ids).groupBy { it.id.appId }
        val actors = actorsOf(states.values)
        val items =
            rows.map { row ->
                val state = checkNotNull(states[row.appId])
                listItem(row, state, stored[row.appId].orEmpty(), actors, today)
            }
        return PageResponse(items, page, serviceQueryRepository.count(filter, today, department))
    }

    /**
     * 앱 상세를 조회한다. `allowedActions`는 요청한 사람의 역할과 상태·진행 중 작업으로 정한다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03). 토큰이 관리자여도 DB의 지금 역할이 관리자가 아니면 거절, 앱이 없을 때 (404, ERR-PROJ-01)
     */
    fun detail(projectId: Long): ServiceDetailResponse {
        val member = currentMemberService.requireRole(MemberRole.ADMIN)
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val today = LocalDate.now(clock)
        val state = checkNotNull(lifecycleStateService.find(projectId, today))
        val checked = appHealthRepository.isHealthChecked(projectId) == true
        val stored = appHealthRepository.findAllByIdAppId(projectId).associateBy { it.env }
        val owner = app.owner
        val template = app.template
        return ServiceDetailResponse(
            projectId = projectId,
            name = app.name,
            type = app.type,
            status = state.status,
            reviewing = state.reviewing,
            owner =
                OwnerResponse(
                    checkNotNull(owner.id),
                    owner.name,
                    owner.department,
                    owner.status != MemberStatus.ACTIVE,
                    owner.employeeNo,
                ),
            domain = app.domain,
            repoUrl = app.repoUrl,
            template = TemplateResponse(checkNotNull(template.id), template.name),
            lastAccessedAt = app.lastAccessedAt,
            expiresAt = app.expiresAt,
            createdAt = app.createdAt,
            environments = environmentDetails(app, stored, checked),
            lifecycle = lifecycleBox(state, today),
            currentOperation = currentOperation(state, actorsOf(listOf(state))),
            lastOperation =
                state.lastOperation?.let {
                    LastOperationResponse(
                        it.operation,
                        it.status,
                        it.failedStep,
                        it.detail,
                        it.finishedAt,
                    )
                },
            allowedActions = state.allowedActions(setOf(PlatformRole.valueOf(member.role.name)), today),
        )
    }

    // 공백일 조회(접속 기록 테이블)가 실패해도 요약은 응답하고, 그 부분만 null로 둡니다(API 명세서 OPS-09).
    private fun lifecycleHalted(today: LocalDate): ServiceSummaryResponse.LifecycleHalted =
        try {
            val gapDates = accessSyncService.gapDates(today)
            ServiceSummaryResponse.LifecycleHalted(gapDates.isNotEmpty(), gapDates)
        } catch (e: Exception) {
            log.warn("수집 공백일을 조회하지 못했습니다. 요약의 자동 정리 중단 표시를 비웁니다. today={}", today, e)
            ServiceSummaryResponse.LifecycleHalted(null, null)
        }

    private fun listItem(
        row: ServiceRow,
        state: LifecycleState,
        stored: List<AppHealth>,
        actors: Map<Long, ActorResponse>,
        today: LocalDate,
    ): ServiceListItem {
        val healthByEnv = stored.associateBy { it.env }
        return ServiceListItem(
            projectId = row.appId,
            name = row.name,
            type = row.type,
            status = row.status,
            reviewing = state.reviewing,
            inactive =
                if (state.inactive) {
                    InactiveResponse(
                        state.detectedOn,
                        state.notifiedOn,
                        state.respondUntil,
                        state.daysLeft(today),
                    )
                } else {
                    null
                },
            currentOperation = currentOperation(state, actors),
            appHealth = row.appHealth,
            environments =
                row.environments.map {
                    EnvironmentSummaryResponse(
                        it,
                        HealthState.of(healthByEnv[it], row.healthChecked),
                        null,
                        null,
                    )
                },
            lastAccessedAt = row.lastAccessedAt,
            owner = OwnerResponse(row.owner.memberId, row.owner.name, row.owner.department, row.owner.retired, row.owner.employeeNo),
            usesAppDatabase = row.usesAppDatabase,
        )
    }

    // PROD가 앱 단위 헬스의 기준 환경이라 먼저 둡니다.
    // 마지막 배포 시각은 배포 플랫폼에 묻고, 배포가 있는 환경이 없으면 부르지 않습니다. 실패하면 그 값만 null입니다(API 명세서 OPS-10).
    private fun environmentDetails(
        app: App,
        stored: Map<AppEnv, AppHealth>,
        checked: Boolean,
    ): List<EnvironmentDetailResponse> {
        val environments = listOfNotNull(app.deployImageName?.let { AppEnv.PROD to it }, app.developImageName?.let { AppEnv.DEV to it })
        val projectId = checkNotNull(app.id)
        val lastDeployedAt =
            if (environments.isEmpty()) emptyMap() else deploymentInfoClient.find(listOf(projectId))[projectId]?.lastDeployedAt.orEmpty()
        return environments.map { (env, artifact) ->
            EnvironmentDetailResponse(
                env = env,
                artifact = artifact,
                health = HealthState.of(stored[env], checked),
                lastHealthyAt = stored[env]?.lastHealthyAt,
                url = serviceUrlProperties.urlOf(app.domain, env),
                lastDeployedAt = lastDeployedAt[env],
            )
        }
    }

    private fun lifecycleBox(
        state: LifecycleState,
        today: LocalDate,
    ) = LifecycleBoxResponse(
        stage = state.stage,
        enteredOn = state.enteredOn,
        nextStageOn = state.nextStageOn,
        daysLeft = state.daysLeft(today),
        notifiedOn = state.notifiedOn,
        respondUntil = state.respondUntil,
        backupTarget = state.backupTarget,
        latestBackup = state.latestBackup?.let { BackupResponse(it.key, it.createdAt) },
        autoStopHalted = state.autoStopHalted,
    )

    private fun currentOperation(
        state: LifecycleState,
        actors: Map<Long, ActorResponse>,
    ): CurrentOperationResponse? =
        state.currentOperation?.let { CurrentOperationResponse(it.operation, it.startedAt, it.actorId?.let(actors::get)) }

    private fun actorsOf(states: Collection<LifecycleState>): Map<Long, ActorResponse> =
        memberRepository
            .findAllById(states.mapNotNull { it.currentOperation?.actorId })
            .associate { checkNotNull(it.id) to ActorResponse(checkNotNull(it.id), it.name) }
}
