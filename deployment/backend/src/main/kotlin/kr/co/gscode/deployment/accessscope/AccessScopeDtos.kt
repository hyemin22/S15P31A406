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
