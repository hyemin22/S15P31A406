package kr.co.gscode.oidcprobe

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.NullSecurityContextRepository
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@SpringBootApplication
class ProbeApplication {
    @Bean
    @ConditionalOnProperty(name = ["probe.mode"], havingValue = "diagnostic", matchIfMissing = true)
    fun probeSecurity(
        http: HttpSecurity,
        registrations: ClientRegistrationRepository,
    ): SecurityFilterChain {
        val resolver = DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization")
        resolver.setAuthorizationRequestCustomizer { builder ->
            OAuth2AuthorizationRequestCustomizers.withPkce().accept(builder)
            builder.additionalParameters { it["prompt"] = "select_account" }
        }
        val users = OidcUserService().apply { setRetrieveUserInfo { false } }
        http
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .securityContext { it.securityContextRepository(NullSecurityContextRepository()) }
            .requestCache { it.disable() }
            .oauth2Login { login ->
                login
                    .authorizationEndpoint { it.authorizationRequestResolver(resolver) }
                    // 회사에서 등록한 콜백 경로입니다. 시작 화면은 /probe입니다.
                    .redirectionEndpoint { it.baseUri("/auth/callback") }
                    .authorizedClientRepository(DiscardAuthorizedClients())
                    .userInfoEndpoint { it.oidcUserService(users) }
                    .successHandler { request, response, authentication ->
                        val claims = (authentication.principal as OidcUser).idToken.claims
                        finish(request, response, ProbeReport.from(claims))
                    }.failureHandler { request, response, failure ->
                        val code = (failure as? OAuth2AuthenticationException)?.error?.errorCode ?: "authentication_failed"
                        finish(request, response, ProbeReport.failure(code))
                    }
            }
        return http.build()
    }
}

private fun finish(
    request: HttpServletRequest,
    response: HttpServletResponse,
    report: ProbeReport,
) {
    request.getSession(false)?.invalidate()
    request.getSession(true).setAttribute("probeReport", report)
    response.setHeader("Cache-Control", "no-store")
    response.setHeader("Referrer-Policy", "no-referrer")
    response.sendRedirect("/probe")
}

// Microsoft 토큰을 세션이나 저장소에 남기지 않습니다.
private class DiscardAuthorizedClients : OAuth2AuthorizedClientRepository {
    override fun <T : OAuth2AuthorizedClient> loadAuthorizedClient(
        clientRegistrationId: String,
        principal: Authentication,
        request: HttpServletRequest,
    ): T? = null

    override fun saveAuthorizedClient(
        authorizedClient: OAuth2AuthorizedClient,
        principal: Authentication,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = Unit

    override fun removeAuthorizedClient(
        clientRegistrationId: String,
        principal: Authentication,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = Unit
}

@RestController
@ConditionalOnProperty(name = ["probe.mode"], havingValue = "diagnostic", matchIfMissing = true)
class ProbeController {
    @GetMapping("/probe", produces = ["text/html;charset=UTF-8"])
    fun report(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): String {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        response.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
        val session = request.getSession(false)
        val report = session?.getAttribute("probeReport") as? ProbeReport
        session?.invalidate()
        return """
            <!doctype html><html lang="ko"><meta charset="utf-8">
            <title>OIDC 로그인 확인 | GSCode</title>
            <h1>회사 OIDC 로그인 확인</h1>
            <p>콜백: http://localhost:3000/auth/callback</p>
            <a href="/oauth2/authorization/entra-corp">회사 계정으로 로그인</a>
            ${report?.html ?: "<p>로그인하면 검증된 ID 토큰의 정보를 한 번 표시합니다.</p>"}
            <p>새로고침하면 결과가 사라집니다. 인증 코드와 토큰 원문은 표시하거나 저장하지 않습니다.</p>
            </html>
            """.trimIndent()
    }
}

fun main(args: Array<String>) {
    runApplication<ProbeApplication>(*args)
}
