package kr.co.gscode.auth.user.dto

import kr.co.gscode.common.auth.PlatformRole
import java.time.OffsetDateTime

data class UserResponse(
    val userId: Long,
    val name: String,
    val employeeNo: String,
    val email: String,
    val role: PlatformRole,
    val status: String,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
)

data class UserPage(
    val data: List<UserResponse>,
    val page: Int,
    val totalCount: Long,
)

data class UserData(
    val data: UserResponse,
)

data class ChangeRoleRequest(
    val role: String,
)
