package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.DevReleaseRevert
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.dto.DevReleaseRevertResponse
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.lifecycle.dto.RestartBlockerItem
import kr.co.gscode.management.lifecycle.dto.RestartCheckResponse
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate

/** 관리자가 시작하는 정리 작업입니다. 시작 기록만 남기고 202로 응답하며, 절차는 리더의 [OperationExecutor]가 진행합니다. */
@Service
class LifecycleActionService(
    private val currentMemberService: CurrentMemberService,
    private val operationStarter: OperationStarter,
    private val lifecycleStateService: LifecycleStateService,
    private val deploymentRuntimeClient: DeploymentRuntimeClient,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 수동 중지를 시작합니다(OPS-06, 기능 명세서 9.3.11). 심사 중이면 중지 절차에서 공개 심사 요청이 자동 취소됩니다.
     *
     * @param reason 중지 사유
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 가동 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun stop(
        projectId: Long,
        reason: String,
    ): OperationStartedResponse = start(projectId, Operation.STOP, reason)

    /**
     * 담당 현업자가 공개된 앱의 운영 중지를 시작합니다(INT-14, S15P31A406-240). 배포 플랫폼이 담당자인지 확인한 뒤 내부 호출로 부르고,
     * 관리자 수동 중지(OPS-06)와 같은 중지 절차를 담당자를 수행자로 남겨 진행합니다. 운영 중(`OPERATING`)인 앱만 받습니다.
     *
     * @param ownerId 중지를 요청한 담당 현업자
     * @param reason 중지 사유
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 운영 중이 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun stopByOwner(
        projectId: Long,
        ownerId: Long,
        reason: String,
    ): OperationStartedResponse =
        startBy(ownerId, projectId, Operation.STOP, reason) {
            lifecycleStateService.find(projectId, LocalDate.now(clock))?.status == AppStatus.OPERATING
        }

    /**
     * 중지된 앱의 재시작을 시작합니다(OPS-07, 기능 명세서 9.3.10).
     * 시작하기 전에 배포 플랫폼에 재시작 전 점검을 묻고, 띄울 수 없는 환경이 있으면 시작하지 않고 환경마다 이유와 할 일을 `fields`에 담아 거절합니다
     * (S15P31A406-398). 배포 플랫폼에 묻지 못하면 점검 없이 시작하고, 기동 확인이 실패를 잡습니다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 중지(`STOPPED`) 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01), 재시작 전 점검에서 띄울 수 없는 환경이 있을 때 (409, ERR-SVC-03)
     */
    fun restart(projectId: Long): OperationStartedResponse =
        start(projectId, Operation.RESTART, reason = null, precheck = ::checkRestart) {
            lifecycleStateService.find(projectId, LocalDate.now(clock))?.nextStageOn?.isAfter(LocalDate.now(clock)) != false
        }

    /**
     * 중단된 앱과 전용 리소스를 영구 삭제한다(LC-03). 중단(`STOPPED`, 이전 보관 `ARCHIVED` 포함)된 앱만 받는다.
     * 정리 배치는 복구 기한이 끝난 이전 비활성 앱(`DISPOSED`)도 같은 작업으로 지우지만, 관리자가 그 기한을 앞당기지는 않는다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 중단 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun delete(
        projectId: Long,
        reason: String,
    ): OperationStartedResponse =
        start(projectId, Operation.DISPOSE, reason) {
            lifecycleStateService.find(projectId, LocalDate.now(clock))?.status in MANUALLY_DELETABLE
        }

    /**
     * 비활성 앱의 백업 복구를 시작합니다(LC-04, 기능 명세서 9.3.12). 끝나면 중단(`STOPPED`) 상태가 되고, 재시작(OPS-07)하면 다시 쓸 수 있습니다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 정리 배치가 비활성화한 앱이 아니거나 백업 삭제일이 됐거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun restore(projectId: Long): OperationStartedResponse {
        val today = LocalDate.now(clock)
        return start(
            projectId,
            Operation.RESTORE,
            reason = null,
        ) { lifecycleStateService.find(projectId, today)?.canRestore(today) == true }
    }

    /**
     * 재시작 전 점검을 조회합니다(OPS-20, S15P31A406-399). 서비스 상세가 「서비스 복구」 버튼을 켤지 정하는 데 쓰고, 재시작(OPS-07)과 같은 점검(INT-07)입니다.
     * 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시킬 때까지 확인용 주소 항목으로 막힙니다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01), 배포 플랫폼에 묻지 못했을 때 (502, ERR-COMMON-07)
     */
    fun restartCheck(projectId: Long): RestartCheckResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        lifecycleStateService.find(projectId, LocalDate.now(clock)) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val blockers =
            try {
                deploymentRuntimeClient.checkRestart(projectId)
            } catch (e: Exception) {
                log.warn("배포 플랫폼에 재시작 전 점검을 묻지 못했습니다. projectId={}", projectId, e)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        return RestartCheckResponse(blockers.isEmpty(), blockers.map { RestartBlockerItem(it.env, it.reason, it.action) })
    }

    /**
     * 실패한 release를 정리합니다(OPS-21, S15P31A406-399). 확인용 주소가 실패한 확인용 배포의 release를 가리키면 배포 정의를 마지막으로 정상 기동한
     * release로 되돌립니다. 바로 끝나는 요청이라 정리 작업 기록(`lifecycle_event`)을 남기지 않고, 배포 플랫폼이 작업·심사·배포가 진행 중인지 확인합니다.
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 배포 플랫폼이 거절했을 때 (409, ERR-SVC-04, `fields`에 `{ field: 배포 플랫폼 오류 코드, reason: 이유 }`), 배포 플랫폼에 묻지 못했을 때 (502, ERR-COMMON-07)
     */
    fun revertDevRelease(projectId: Long): DevReleaseRevertResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        lifecycleStateService.find(projectId, LocalDate.now(clock)) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val result =
            try {
                deploymentRuntimeClient.revertDevRelease(projectId)
            } catch (e: Exception) {
                log.warn("배포 플랫폼에 실패한 release 정리를 요청하지 못했습니다. projectId={}", projectId, e)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }
        return when (result) {
            is DevReleaseRevert.Reverted -> {
                log.info("실패한 release를 정리했습니다. projectId={} from={} to={} adminId={}", projectId, result.from, result.to, admin.id)
                DevReleaseRevertResponse(projectId, result.from, result.to)
            }
            is DevReleaseRevert.Refused ->
                throw BusinessException(
                    ErrorCode.DEV_RELEASE_NOT_REVERTED,
                    listOf(ErrorResponse.FieldError(result.code, result.message)),
                )
        }
    }

    private fun start(
        projectId: Long,
        operation: Operation,
        reason: String?,
        precheck: (Long) -> Unit = {},
        startable: () -> Boolean = { true },
    ): OperationStartedResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        precheck(projectId)
        return startBy(admin.id, projectId, operation, reason, startable)
    }

    private fun startBy(
        actorId: Long?,
        projectId: Long,
        operation: Operation,
        reason: String?,
        startable: () -> Boolean,
    ): OperationStartedResponse =
        when (val result = operationStarter.start(projectId, operation, actorId, reason, startable)) {
            is StartResult.Started -> OperationStartedResponse(projectId, operation, result.eventId, result.startedAt)
            is StartResult.Busy, is StartResult.NotStartable, StartResult.Promoting ->
                throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
            StartResult.NotFound -> throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        }

    private fun checkRestart(projectId: Long) {
        val blockers =
            try {
                deploymentRuntimeClient.checkRestart(projectId)
            } catch (e: Exception) {
                log.warn("배포 플랫폼에 재시작 전 점검을 묻지 못해 점검 없이 시작합니다. projectId={}", projectId, e)
                return
            }
        if (blockers.isEmpty()) return
        throw BusinessException(
            ErrorCode.RESTART_BLOCKED,
            blockers.map { ErrorResponse.FieldError(it.env.name, "${it.reason} ${it.action}") },
        )
    }

    private companion object {
        /** 관리자가 영구 삭제할 수 있는 상태(LC-03) */
        val MANUALLY_DELETABLE = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
    }
}
