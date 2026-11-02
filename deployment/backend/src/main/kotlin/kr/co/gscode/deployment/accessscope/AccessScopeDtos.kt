package kr.co.gscode.deployment.accessscope

/** 공개 범위로 고를 수 있는 부서입니다(SCOPE-01). `memberCount`는 그 부서의 활동 중인 회원 수입니다. */
data class DepartmentResponse(
    val department: String,
    val memberCount: Long,
)

/** 공개 범위로 고를 수 있는 사용자입니다(SCOPE-02). 같은 이름을 구분하도록 부서와 이메일을 함께 줍니다. 부서는 이전 회원이면 null일 수 있습니다. */
data class MemberCandidateResponse(
    val memberId: Long,
    val name: String,
    val department: String?,
    val email: String,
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
