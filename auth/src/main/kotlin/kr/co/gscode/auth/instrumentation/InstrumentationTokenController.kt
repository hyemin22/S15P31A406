package kr.co.gscode.auth.instrumentation

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class IssueInstrumentationTokenRequest(
    val purpose: InstrumentationPurpose,
)

// 자동 toString에 토큰을 포함하지 않습니다.
class IssuedInstrumentationToken(
    val accessToken: String,
    val tokenType: String,
    val purpose: InstrumentationPurpose,
    val audience: String,
    val scope: String,
    val expiresAt: OffsetDateTime,
)

data class InstrumentationTokenData(
    val data: IssuedInstrumentationToken,
)

@RestController
class InstrumentationTokenController(
    private val issuer: InstrumentationTokenIssuer,
) {
    @PostMapping("/api/v1/auth/service-tokens")
    @PreAuthorize("@platformAuthorization.isAdmin(authentication)")
    fun issue(
        @RequestBody request: IssueInstrumentationTokenRequest,
        response: HttpServletResponse,
    ): InstrumentationTokenData {
        val jwt = issuer.issue(request.purpose)
        response.status = 201
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Pragma", "no-cache")
        response.setHeader("Referrer-Policy", "no-referrer")
        return InstrumentationTokenData(
            IssuedInstrumentationToken(
                jwt.tokenValue,
                "Bearer",
                request.purpose,
                request.purpose.audience,
                request.purpose.scope,
                requireNotNull(jwt.expiresAt).atOffset(ZoneOffset.ofHours(9)),
            ),
        )
    }
}

@RestControllerAdvice(assignableTypes = [InstrumentationTokenController::class])
class InstrumentationTokenErrors(
    private val errors: SecurityErrors,
) {
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalid(response: HttpServletResponse) = errors.write(response, 400, "ERR-COMMON-01", "계측 토큰 용도를 확인해 주세요.")
}
