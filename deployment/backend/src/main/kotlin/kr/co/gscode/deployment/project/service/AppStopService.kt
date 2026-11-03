package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.dto.ProjectStopResponse
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.rollback.RollbackGuard
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

/**
 * PROJ-16 담당 현업자의 운영 중지(S15P31A406-240). 공개된 앱을 담당자가 직접 내리는 기능이고, 관리자 수동 중지(OPS-06)와 같은 중지 절차를
 * 운영 관리 내부 API(INT-14)로 시작합니다. 공개 주소가 닫히고 앱 스토어에서 빠지며, 앱 DB는 백업한 뒤 지우고 중지 90일 뒤 삭제합니다.
 * 다시 운영하려면 확인용 배포를 한 뒤 공개 요청(DEP-02)으로 심사를 받습니다.
 *
 * - 담당 현업자만 합니다. 관리자는 운영 관리의 서비스 중지(OPS-06)를 씁니다.
 * - 운영 중(`OPERATING`)인 앱만 받습니다. 운영 관리 작업이 이미 진행 중이면 ERR-SVC-01, 롤백(DEP-13)이 진행 중이면 ERR-DEP-17입니다.
 *   롤백은 공개 DB를 백업으로 바꾸고 공개 주소를 옮기는 중이라, 중지가 그 사이에 공개 DB를 백업·삭제하면 안 되기 때문입니다.
 * - 권한·상태 확인만 트랜잭션 안에서 하고, 운영 관리를 기다리는 동안은 DB 연결을 잡지 않습니다. 그 사이에 상태가 바뀌면 운영 관리가 앱 행을 잠그고 다시 확인합니다.
 */
@Service
class AppStopService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val appCleanupGuard: AppCleanupGuard,
    private val opsStopClient: OpsStopClient,
    private val transactionTemplate: TransactionTemplate,
    private val rollbackGuard: RollbackGuard,
) {
    fun stop(
        memberId: Long,
        projectId: Long,
        reason: String,
    ): ProjectStopResponse {
        transactionTemplate.executeWithoutResult { checkStoppable(memberId, projectId) }
        val started = opsStopClient.stop(projectId, memberId, reason)
        return ProjectStopResponse(projectId, started.eventId, started.startedAt)
    }

    private fun checkStoppable(
        memberId: Long,
        projectId: Long,
    ) {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != memberId) throw BusinessException(ErrorCode.FORBIDDEN)
        appCleanupGuard.requireNoRunningOperation(app)
        if (app.status != AppStatus.OPERATING) throw BusinessException(ErrorCode.APP_NOT_OPERATING)
        rollbackGuard.requireNotRollingBack(projectId)
    }
}
