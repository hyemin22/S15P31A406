package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate

/** 관리자가 시작하는 정리 작업입니다. 시작 기록만 남기고 202로 응답하며, 절차는 리더의 [OperationExecutor]가 진행합니다. */
@Service
class LifecycleActionService(
    private val currentMemberService: CurrentMemberService,
    private val operationStarter: OperationStarter,
    private val lifecycleStateService: LifecycleStateService,
    private val clock: Clock,
) {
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
     * 중지된 앱의 재시작을 시작합니다(OPS-07, 기능 명세서 9.3.10).
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 중지(`STOPPED`) 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun restart(projectId: Long): OperationStartedResponse =
        start(projectId, Operation.RESTART, reason = null) {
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

    private fun start(
        projectId: Long,
        operation: Operation,
        reason: String?,
        startable: () -> Boolean = { true },
    ): OperationStartedResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        return when (val result = operationStarter.start(projectId, operation, admin.id, reason, startable)) {
            is StartResult.Started -> OperationStartedResponse(projectId, operation, result.eventId, result.startedAt)
            is StartResult.Busy, is StartResult.NotStartable -> throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
            StartResult.NotFound -> throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        }
    }

    private companion object {
        /** 관리자가 영구 삭제할 수 있는 상태(LC-03) */
        val MANUALLY_DELETABLE = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED)
    }
}
