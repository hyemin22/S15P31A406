package kr.co.gscode.management.member.dto

import kr.co.gscode.management.member.domain.Member

/** 회원 검색(OPS-13) 결과 한 명입니다. 담당 현업자 변경 대화상자의 후보로 씁니다. */
data class MemberSearchItem(
    val memberId: Long,
    val name: String,
    val email: String,
    val employeeNo: String?,
    val department: String?,
) {
    companion object {
        fun from(member: Member) =
            MemberSearchItem(checkNotNull(member.id), member.name, member.email, member.employeeNo, member.department)
    }
}
