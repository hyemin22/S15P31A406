package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import org.springframework.stereotype.Service

/** 관리자가 시작하는 정리 작업입니다. 시작 기록만 남기고 202로 응답하며, 절차는 리더의 [OperationExecutor]가 진행합니다. */
@Service
class LifecycleActionService(
    private val currentMemberService: CurrentMemberService,
    private val operationStarter: OperationStarter,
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
    fun restart(projectId: Long): OperationStartedResponse = start(projectId, Operation.RESTART, reason = null)

    /**
     * 중지된 앱의 수동 보관을 시작합니다(LC-03, 기능 명세서 9.3.11). 보관 절차는 자동 보관(9.3.8)과 같습니다.
     *
     * @param reason 보관 사유
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 중지(`STOPPED`) 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun archive(
        projectId: Long,
        reason: String,
    ): OperationStartedResponse = start(projectId, Operation.ARCHIVE, reason)

    /**
     * 보관된 앱의 복구를 시작합니다(LC-04, 기능 명세서 9.3.12).
     *
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     * 보관(`ARCHIVED`) 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01)
     */
    fun restore(projectId: Long): OperationStartedResponse = start(projectId, Operation.RESTORE, reason = null)

    private fun start(
        projectId: Long,
        operation: Operation,
        reason: String?,
    ): OperationStartedResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        return when (val result = operationStarter.start(projectId, operation, admin.id, reason)) {
            is StartResult.Started -> OperationStartedResponse(projectId, operation, result.eventId, result.startedAt)
            is StartResult.Busy, is StartResult.NotStartable -> throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
            StartResult.NotFound -> throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        }
    }
}
