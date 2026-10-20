package kr.co.gscode.auth.user.dto

import kr.co.gscode.common.auth.PlatformRole

data class CurrentUserResponse(
    val memberId: Long,
    val name: String,
    val email: String,
    val employeeNo: String,
    val role: PlatformRole,
)
