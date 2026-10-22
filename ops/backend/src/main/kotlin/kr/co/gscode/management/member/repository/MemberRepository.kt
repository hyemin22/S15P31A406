package kr.co.gscode.management.member.repository

import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import org.springframework.data.jpa.repository.JpaRepository

interface MemberRepository : JpaRepository<Member, Long> {
    /** 알림을 받을 관리자 목록처럼, 역할과 상태로 회원을 찾습니다. */
    fun findAllByRoleAndStatus(
        role: MemberRole,
        status: MemberStatus,
    ): List<Member>

    /** 접속에서 뺄 관리자·승인자처럼, 역할로만 회원을 찾습니다(퇴사자 포함). */
    fun findAllByRoleIn(roles: Collection<MemberRole>): List<Member>
}
