package kr.co.gscode.auth.saml

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.security.SecurityErrors
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@EnableConfigurationProperties(SamlProperties::class)
class SamlLoginController(
    private val properties: SamlProperties,
    private val errors: SecurityErrors,
    private val flows: AppLoginFlowRepository,
    private val appAccess: AppAccessProperties,
    private val appErrors: AppAccessErrors,
) {
    @GetMapping("/api/v1/auth/sso/login")
    fun login(
        response: HttpServletResponse,
        @RequestParam(required = false) appState: String?,
    ) {
        response.setHeader("Cache-Control", "no-store")
        if (!properties.enabled) {
            errors.write(response, 503, "ERR-AUTH-04", "SSO 연동 설정이 준비되지 않았습니다.")
            return
        }
        try {
            if (appState != null) {
                if (!appAccess.enabled) throw AppAccessFailure(404)
                flows.find(appState)
            }
            response.sendRedirect("/saml2/authenticate/azure" + (appState?.let { "?appState=" + it } ?: ""))
        } catch (failure: AppAccessFailure) {
            appErrors.write(response, failure.status)
        } catch (_: org.springframework.dao.DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
        }
    }
}
