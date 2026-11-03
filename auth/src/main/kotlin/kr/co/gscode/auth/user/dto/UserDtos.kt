package kr.co.gscode.auth.user.dto

import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.common.auth.PlatformRole
import java.time.OffsetDateTime

data class UserResponse(
    val userId: Long,
    val name: String,
    val email: String,
    val employeeNo: String?,
    val department: String?,
    val role: PlatformRole,
    val status: String,
    /** 로그인한 Entra 테넌트(CORP·DEV). 회원 식별자의 tid로 정하며, 켜진 등록 정보와 맞지 않으면 null입니다. */
    val identityProvider: IdentityProvider?,
    /** 폐기되지 않은 프로젝트를 담당할 수 있는 최대 개수입니다. 기본 5개이고 관리자가 바꿀 수 있습니다(USER-06). */
    val projectLimit: Int,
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

data class ChangeProjectLimitRequest(
    val projectLimit: Int?,
)
