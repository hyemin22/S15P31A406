package kr.co.gscode.deployment.accessscope

/** 공개 범위로 고를 수 있는 부서입니다(SCOPE-01). 직원 수를 알리지 않도록 이름만 줍니다(S15P31A406-428). */
data class DepartmentResponse(
    val department: String,
)

/** 이름·사번으로 확인한 사용자입니다(SCOPE-02). 찾지 못하면 [found]가 false이고 [member]는 null입니다. */
data class MemberLookupResponse(
    val found: Boolean,
    val member: ScopeMemberResponse?,
) {
    companion object {
        val NOT_FOUND = MemberLookupResponse(false, null)
    }
}

/** 공개 범위에 넣을 사용자입니다. 이메일·사번은 주지 않습니다. 부서는 이전 회원이면 null일 수 있습니다. */
data class ScopeMemberResponse(
    val memberId: Long,
    val name: String,
    val department: String?,
)

/** 앱의 유효 공개 범위 종류입니다(S15P31A406-424). 앱 스토어 카드·상세가 「공개」·「일부 공개」 배지로 보여 줍니다. */
enum class AccessScopeType {
    /** 사내 전체(공개). 승인된 공개 요청이 없는 앱도 사내 전체입니다. */
    COMPANY_WIDE,

    /** 고른 부서·사용자에게만 공개(일부 공개) */
    LIMITED,
}

/** 일부 공개인 앱이 고른 대상입니다. 앱 상세(PROJ-02)가 담당 현업자·관리자에게만 줍니다. 사용자는 이름 대신 수만 줍니다. */
data class AccessScopeTargets(
    val departments: List<String>,
    val memberCount: Int,
)
