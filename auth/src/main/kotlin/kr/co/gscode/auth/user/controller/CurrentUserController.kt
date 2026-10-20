package kr.co.gscode.auth.user.controller

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.user.repository.CurrentUserRepository
import kr.co.gscode.common.auth.PlatformPrincipal
import org.springframework.dao.DataAccessException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class CurrentUserController(
    private val users: CurrentUserRepository,
    private val errors: SecurityErrors,
) {
    @GetMapping("/api/v1/users/me")
    fun me(
        @AuthenticationPrincipal jwt: Jwt,
        response: HttpServletResponse,
    ): Any? {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Pragma", "no-cache")
        return try {
            // 요청 파라미터의 회원 ID는 사용하지 않습니다.
            val profile = users.findActive(PlatformPrincipal.from(jwt).memberId)
            if (profile == null) {
                errors.write(response, 401, "ERR-AUTH-03", "유효하지 않은 사용자입니다.")
                null
            } else {
                mapOf("data" to profile)
            }
        } catch (_: DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
            null
        }
    }
}
