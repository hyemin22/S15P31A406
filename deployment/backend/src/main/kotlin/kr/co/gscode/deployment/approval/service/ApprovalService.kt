package kr.co.gscode.deployment.approval.service

import kr.co.gscode.deployment.approval.dto.ReviewResultResponse
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 공개 배포 요청을 승인·보완 요청·반려합니다.
 * 승인자를 요청마다 지정하지 않고, 승인 권한([REVIEWER_ROLES])이 있는 회원 누구나 처리합니다. 단, 자기 요청은 처리할 수 없습니다.
 */
@Service
@Transactional(readOnly = true)
class ApprovalService(
    private val publishRequestRepository: PublishRequestRepository,
    private val memberRepository: MemberRepository,
) {
    /**
     * 승인 대기 중인 요청에 판정을 기록합니다. 요청 행을 잠근 뒤 상태를 확인하므로, 여러 승인자가 동시에 처리해도 하나만 성공하고
     * 나머지는 ERR-APR-01을 받습니다.
     *
     * 승인 뒤 공개 배포 시작과 운영 데이터 읽기 전용 계정 발급은 아직 하지 않습니다. 공개 배포 파이프라인이 준비되면 여기서 시작합니다.
     */
    @Transactional
    fun decide(
        memberId: Long,
        deploymentId: Long,
        decision: ReviewDecision,
        reason: String?,
    ): ReviewResultResponse {
        val reviewer = findReviewer(memberId)
        val comment = reason?.trim()?.ifEmpty { null }
        if (decision.requiresReason && comment == null) throw BusinessException(ErrorCode.APPROVAL_REASON_REQUIRED)

        val request =
            publishRequestRepository.findByIdForUpdate(deploymentId)
                ?: throw BusinessException(ErrorCode.DEPLOYMENT_NOT_FOUND)
        if (request.requester.id == reviewer.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (!request.isPending) throw BusinessException(ErrorCode.APPROVAL_ALREADY_DECIDED)

        request.decide(decision, reviewer, comment)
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
