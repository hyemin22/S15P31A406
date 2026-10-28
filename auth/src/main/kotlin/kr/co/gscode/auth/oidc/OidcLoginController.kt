package kr.co.gscode.auth.oidc

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@RestController
@EnableConfigurationProperties(OidcProperties::class)
class OidcLoginController(
    private val properties: OidcProperties,
    private val errors: SecurityErrors,
    private val flows: AppLoginFlowRepository,
    private val appAccess: AppAccessProperties,
    private val appErrors: AppAccessErrors,
    browser: AuthProperties,
) {
    private val portalLogin = URI(browser.successUrl).resolve("/login").toASCIIString()

    /** 로그인 화면이 켜진 등록 정보만 버튼으로 보여 주도록 알려 줍니다. 개발용을 끄면 목록에서 빠집니다. */
    @GetMapping("/api/v1/auth/sso/providers")
    fun providers(response: HttpServletResponse): Map<String, List<IdentityProvider>> {
        response.setHeader("Cache-Control", "no-store")
        return mapOf("data" to properties.providers)
    }

    /**
     * provider(CORP|DEV)를 주면 그 테넌트로 로그인합니다. 주지 않았을 때 켜진 등록 정보가 하나면 바로 그쪽으로 보내고,
     * 둘이면 포털 로그인 화면에서 고르게 합니다(앱 로그인의 appState는 그대로 넘깁니다).
     */
    @GetMapping("/api/v1/auth/sso/login")
    fun login(
        response: HttpServletResponse,
        @RequestParam(required = false) provider: String?,
        @RequestParam(required = false) appState: String?,
    ) {
        response.setHeader("Cache-Control", "no-store")
        if (!properties.enabled) {
            errors.write(response, 503, "ERR-AUTH-04", "SSO 연동 설정이 준비되지 않았습니다.")
            return
        }
        val selected =
            if (provider == null) {
                properties.providers.singleOrNull()
            } else {
                properties.providers.find { it.name == provider } ?: run {
                    errors.write(
                        response,
                        400,
                        "ERR-COMMON-01",
                        "요청 값이 올바르지 않습니다.",
                        listOf(mapOf("field" to "provider", "reason" to "사용할 수 없는 로그인 방식입니다.")),
                    )
                    return
                }
            }
        try {
            if (appState != null) {
                if (!appAccess.enabled) throw AppAccessFailure(404)
                flows.find(appState)
            }
            val query = appState?.let { "?appState=" + URLEncoder.encode(it, StandardCharsets.UTF_8) } ?: ""
            response.sendRedirect((selected?.startPath ?: portalLogin) + query)
        } catch (failure: AppAccessFailure) {
            appErrors.write(response, failure.status)
        } catch (_: org.springframework.dao.DataAccessException) {
            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
        }
    }
}
