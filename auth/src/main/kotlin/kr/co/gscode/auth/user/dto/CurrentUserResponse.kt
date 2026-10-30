package kr.co.gscode.auth.user.dto

import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.common.auth.PlatformRole

data class CurrentUserResponse(
    val memberId: Long,
    val name: String,
    val email: String,
    val employeeNo: String?,
    val department: String?,
    val role: PlatformRole,
    /** 로그인한 Entra 테넌트(CORP·DEV). 회원 식별자의 tid로 정하며, 켜진 등록 정보와 맞지 않으면 null입니다. */
    val identityProvider: IdentityProvider?,
)
