package kr.co.gscode.auth.oidc

import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.controller.RefreshCookies
import kr.co.gscode.auth.session.service.SessionService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.registration.ClientRegistrations
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.NullSecurityContextRepository

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["auth.oidc.enabled"], havingValue = "true")
class OidcSecurityConfiguration {
    @Bean
    fun oidcRequests(flows: AppLoginFlowRepository): ConcurrentOidcRequestRepository = ConcurrentOidcRequestRepository(flows)

    @Bean
    fun clientRegistrationRepository(properties: OidcProperties): ClientRegistrationRepository =
        InMemoryClientRegistrationRepository(
            ClientRegistrations
                .fromIssuerLocation(properties.issuerUri)
                .registrationId(OidcProperties.REGISTRATION_ID)
                .clientId(properties.clientId)
                .clientSecret(properties.clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .redirectUri(properties.redirectUri)
                .scope("openid", "profile", "email")
                .build(),
        )

    @Bean
    fun oidcRequestResolver(
        registrations: ClientRegistrationRepository,
        properties: OidcProperties,
    ): OAuth2AuthorizationRequestResolver =
        DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization").apply {
            setAuthorizationRequestCustomizer { builder ->
                OAuth2AuthorizationRequestCustomizers.withPkce().accept(builder)
                builder.additionalParameters { parameters ->
                    parameters["response_mode"] = "query"
                    if (properties.forceLogin) parameters["prompt"] = "login"
                }
            }
        }

    @Bean
    @Order(1)
    fun oidcFilterChain(
        http: HttpSecurity,
        registrations: ClientRegistrationRepository,
        properties: OidcProperties,
        browser: AuthProperties,
        sessions: SessionService,
        cookies: RefreshCookies,
        browserCookies: BrowserCookies,
        appAccess: AppAccessService,
        errors: SecurityErrors,
        appErrors: AppAccessErrors,
        requests: ConcurrentOidcRequestRepository,
        resolver: OAuth2AuthorizationRequestResolver,
    ): SecurityFilterChain {
        // 로그인에 필요한 정보는 검증된 ID 토큰에서만 읽고 Graph/UserInfo 추가 권한을 요청하지 않습니다.
        val users = OidcUserService().apply { setRetrieveUserInfo { false } }
        http
            .securityMatcher(OidcProperties.START_PATH, properties.callbackPath)
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .csrf { it.ignoringRequestMatchers(properties.callbackPath) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED) }
            .securityContext { it.securityContextRepository(NullSecurityContextRepository()) }
            .requestCache { it.disable() }
            .logout { it.disable() }
            .addFilterBefore(OidcStartFilter(requests, browserCookies, appErrors), OAuth2AuthorizationRequestRedirectFilter::class.java)
            .oauth2Login { login ->
                login
                    .clientRegistrationRepository(registrations)
                    .authorizedClientRepository(LoginOnlyAuthorizedClients())
                    .authorizationEndpoint { it.authorizationRequestRepository(requests).authorizationRequestResolver(resolver) }
                    .redirectionEndpoint { it.baseUri(properties.callbackPath) }
                    .userInfoEndpoint { it.oidcUserService(users) }
                    .successHandler { request, response, authentication ->
                        response.setHeader("Cache-Control", "no-store")
                        response.setHeader("Referrer-Policy", "no-referrer")
                        try {
                            val claims = OidcLoginClaims.read(authentication.principal as OidcUser, properties)
                            val httpSession = request.getSession(true)
                            val grant =
                                synchronized(httpSession) {
                                    val existing =
                                        httpSession.getAttribute(ConcurrentOidcRequestRepository.BROWSER_TOKEN) as? String
                                            ?: browserCookies.read(request)
                                    sessions
                                        .browserLogin(claims.subject, claims.name, claims.email, claims.employeeNo, existing)
                                        .also { httpSession.setAttribute(ConcurrentOidcRequestRepository.BROWSER_TOKEN, it.browserToken) }
                                }
                            request.changeSessionId()
                            cookies.set(response, grant)
                            val appState = request.getAttribute(ConcurrentOidcRequestRepository.APP_STATE) as? String
                            response.sendRedirect(
                                if (appState ==
                                    null
                                ) {
                                    browser.successUrl
                                } else {
                                    appAccess.login(appState, grant.browserToken)
                                },
                            )
                        } catch (failure: AppAccessFailure) {
                            appErrors.write(response, failure.status)
                        } catch (_: org.springframework.transaction.TransactionException) {
                            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
                        } catch (_: org.springframework.dao.DataAccessException) {
                            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
                        } catch (_: org.springframework.security.core.AuthenticationException) {
                            errors.write(response, 401, "ERR-AUTH-01", "SSO 인증 응답이 유효하지 않습니다.")
                        }
                    }.failureHandler { _, response, _ ->
                        response.setHeader("Cache-Control", "no-store")
                        response.setHeader("Referrer-Policy", "no-referrer")
                        errors.write(response, 401, "ERR-AUTH-01", "SSO 인증 응답이 유효하지 않습니다.")
                    }
            }
        return http.build()
    }
}
