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
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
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

/** 회사·개발용 등록 정보 가운데 하나라도 켜져 있으면 OIDC 로그인을 엽니다. 판단 기준은 [OidcRegistrationProperties.active]와 같습니다. */
class OidcEnabledCondition : Condition {
    override fun matches(
        context: ConditionContext,
        metadata: AnnotatedTypeMetadata,
    ): Boolean =
        listOf("corp", "dev").any { name ->
            context.environment.getProperty("auth.oidc.$name.enabled", Boolean::class.java, true) &&
                !context.environment.getProperty("auth.oidc.$name.issuer-uri").isNullOrBlank()
        }
}

@Configuration(proxyBeanMethods = false)
@Conditional(OidcEnabledCondition::class)
class OidcSecurityConfiguration {
    @Bean
    fun oidcRequests(flows: AppLoginFlowRepository): ConcurrentOidcRequestRepository = ConcurrentOidcRequestRepository(flows)

    @Bean
    fun clientRegistrationRepository(properties: OidcProperties): ClientRegistrationRepository =
        InMemoryClientRegistrationRepository(
            properties.providers.map { provider ->
                val registration = properties.registration(provider)
                ClientRegistrations
                    .fromIssuerLocation(registration.issuerUri)
                    .registrationId(provider.registrationId)
                    .clientId(registration.clientId)
                    .clientSecret(registration.clientSecret)
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                    .redirectUri(properties.redirectUri(provider))
                    .scope("openid", "profile", "email")
                    .build()
            },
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
        // 꺼진 등록 정보의 시작·콜백 주소는 이 체인에 넣지 않아 로그인할 수 없습니다.
        val callbacks = properties.providers.map { it.callbackPath }.toTypedArray()
        http
            .securityMatcher(*properties.providers.map { it.startPath }.toTypedArray(), *callbacks)
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .csrf { it.ignoringRequestMatchers(*callbacks) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED) }
            .securityContext { it.securityContextRepository(NullSecurityContextRepository()) }
            .requestCache { it.disable() }
            .logout { it.disable() }
            .addFilterBefore(
                OidcStartFilter(properties.providers.map { it.startPath }.toSet(), requests, browserCookies, appErrors),
                OAuth2AuthorizationRequestRedirectFilter::class.java,
            ).oauth2Login { login ->
                login
                    .clientRegistrationRepository(registrations)
                    .authorizedClientRepository(LoginOnlyAuthorizedClients())
                    .authorizationEndpoint { it.authorizationRequestRepository(requests).authorizationRequestResolver(resolver) }
                    .redirectionEndpoint { it.baseUri(IdentityProvider.CALLBACK_PREFIX + "*") }
                    .userInfoEndpoint { it.oidcUserService(users) }
                    .successHandler { request, response, authentication ->
                        response.setHeader("Cache-Control", "no-store")
                        response.setHeader("Referrer-Policy", "no-referrer")
                        try {
                            val token = authentication as OAuth2AuthenticationToken
                            val provider = requireNotNull(IdentityProvider.of(token.authorizedClientRegistrationId))
                            val claims = OidcLoginClaims.read(token.principal as OidcUser, properties, provider)
                            val httpSession = request.getSession(true)
                            val grant =
                                synchronized(httpSession) {
                                    val existing =
                                        httpSession.getAttribute(ConcurrentOidcRequestRepository.BROWSER_TOKEN) as? String
                                            ?: browserCookies.read(request)
                                    sessions
                                        .browserLogin(
                                            claims.subject,
                                            claims.name,
                                            claims.email,
                                            existing,
                                            claims.employeeNo,
                                            claims.department,
                                        ).also { httpSession.setAttribute(ConcurrentOidcRequestRepository.BROWSER_TOKEN, it.browserToken) }
                                }
                            request.changeSessionId()
                            cookies.set(response, grant)
                            val appState = request.getAttribute(ConcurrentOidcRequestRepository.APP_STATE) as? String
                            response.sendRedirect(
                                if (appState ==
                                    null
                                ) {
                                    grant.newMemberId?.let { "${browser.successUrl}?newMember=$it" } ?: browser.successUrl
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
