package kr.co.gscode.auth.user.controller

import io.swagger.v3.oas.annotations.security.SecurityRequirement
import kr.co.gscode.auth.user.dto.ChangeProjectLimitRequest
import kr.co.gscode.auth.user.dto.ChangeRoleRequest
import kr.co.gscode.auth.user.dto.UserData
import kr.co.gscode.auth.user.service.UserException
import kr.co.gscode.auth.user.service.UserService
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@SecurityRequirement(name = "platformBearer")
@RequestMapping("/api/v1/users")
class UserController(
    private val users: UserService,
) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "") keyword: String,
        @RequestParam(required = false) role: PlatformRole?,
        @RequestParam(defaultValue = "1") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ) = users.list(keyword, role, page, size)

    @GetMapping("/{userId}")
    fun detail(
        @PathVariable userId: Long,
    ) = UserData(users.detail(userId))

    @PatchMapping("/{userId}/role")
    fun changeRole(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable userId: Long,
        @RequestBody request: ChangeRoleRequest,
    ): UserData {
        val role =
            PlatformRole.entries.find { it.name == request.role }
                ?: throw UserException(400, "ERR-USER-02", "지원하지 않는 역할입니다.", "role")
        return UserData(users.changeRole(requireNotNull(jwt.subject).toLong(), UUID.fromString(jwt.getClaimAsString("sid")), userId, role))
    }

    @PatchMapping("/{userId}/project-limit")
    fun changeProjectLimit(
        @PathVariable userId: Long,
        @RequestBody request: ChangeProjectLimitRequest,
    ) = UserData(users.changeProjectLimit(userId, request.projectLimit))
}
