package kr.co.gscode.management.member.service

import kr.co.gscode.management.global.auth.CurrentMemberProvider
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 요청한 회원의 역할을 확인합니다(기능 명세서 9.4.2). 역할은 회원 테이블 값이 기준이라, 로컬 모드(`X-Member-Id`)와 JWT 모드에서 같게 동작합니다.
 */
@Service
@Transactional(readOnly = true)
class CurrentMemberService(
    private val currentMemberProvider: CurrentMemberProvider,
    private val memberRepository: MemberRepository,
) {
    /**
     * 요청한 회원이 활동 중이고 [roles] 중 하나의 역할인지 확인합니다.
     *
     * @param roles 허용할 역할
     * @return 요청한 회원
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 역할이 맞지 않거나 퇴사자일 때 (403, ERR-COMMON-03)
     */
    fun requireRole(vararg roles: MemberRole): Member {
        val member = requireActive()
        if (member.role !in roles) throw BusinessException(ErrorCode.FORBIDDEN)
        return member
    }

    /**
     * 요청한 회원이 활동 중인지 확인합니다. 역할 대신 담당자인지로 허용하는 API(OPS-02 등)가 먼저 부릅니다.
     *
     * @return 요청한 회원
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 퇴사자일 때 (403, ERR-COMMON-03)
     */
    fun requireActive(): Member {
        val member =
            memberRepository.findById(currentMemberProvider.currentMemberId()).orElse(null)
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (member.status != MemberStatus.ACTIVE) throw BusinessException(ErrorCode.FORBIDDEN)
        return member
    }
}
