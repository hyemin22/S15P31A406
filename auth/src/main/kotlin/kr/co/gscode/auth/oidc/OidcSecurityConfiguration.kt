package kr.co.gscode.auth.oidc

import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.loginstate.LoginStateCodec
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
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.NullSecurityContextRepository
import java.time.Clock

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
    fun oidcRequests(
        flows: AppLoginFlowRepository,
        registrations: ClientRegistrationRepository,
        codec: LoginStateCodec,
        clock: Clock,
    ): ConcurrentOidcRequestRepository = ConcurrentOidcRequestRepository(flows, registrations, codec, clock)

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
                // state·PKCE 검증값·nonce를 32바이트 난수(base64url 43자)로 만듭니다. 프레임워크 기본값(96바이트)보다 짧아
                // 로그인 진행 쿠키(JWE)가 작아지고, state는 쿠키 이름(__Host-gscode_oidc_<state>)에 그대로 쓸 수 있습니다.
                val verifier = LoginStateCodec.randomToken()
                val nonce = LoginStateCodec.randomToken()
                builder.state(LoginStateCodec.randomToken())
                builder.attributes { attributes ->
                    attributes[PkceParameterNames.CODE_VERIFIER] = verifier
                    attributes[OidcParameterNames.NONCE] = nonce
                }
                builder.additionalParameters { parameters ->
                    parameters[PkceParameterNames.CODE_CHALLENGE] = LoginStateCodec.s256(verifier)
                    parameters[PkceParameterNames.CODE_CHALLENGE_METHOD] = "S256"
                    parameters[OidcParameterNames.NONCE] = LoginStateCodec.s256(nonce)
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
        logins: OidcBrowserLogins,
    ): SecurityFilterChain {
        // 로그인에 필요한 정보는 검증된 ID 토큰에서만 읽고 Graph/UserInfo 추가 권한을 요청하지 않습니다.
        val users = OidcUserService().apply { setRetrieveUserInfo { false } }
        // 꺼진 등록 정보의 시작·콜백 주소는 이 체인에 넣지 않아 로그인할 수 없습니다.
        val callbacks = properties.providers.map { it.callbackPath }.toTypedArray()
        http
            .securityMatcher(*properties.providers.map { it.startPath }.toTypedArray(), *callbacks)
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            // 로그인 진행 정보는 JWE 쿠키에 있어 HttpSession을 쓰지 않습니다(ADR 0060). 시작·콜백은 GET이고 login CSRF는
            // __Host- 쿠키의 state가 막으므로, 세션에 토큰을 저장하는 CSRF 저장소를 쓰지 않습니다.
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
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
                            val pending =
                                request.getAttribute(ConcurrentOidcRequestRepository.LOGIN_STATE)
                                    as ConcurrentOidcRequestRepository.PendingLogin
                            // 같은 로그인 진행 쿠키를 다시 보내도 한 번만 성공합니다. 브라우저는 콜백 응답에서 이미 쿠키를 지웠습니다.
                            if (!logins.claim(pending.state, pending.remaining)) {
                                throw org.springframework.security.authentication
                                    .BadCredentialsException("이미 사용한 로그인 요청입니다.")
                            }
                            val grant =
                                logins.login(requests.browserId(request), browserCookies.read(request)) { existing ->
                                    sessions.browserLogin(
                                        claims.subject,
                                        claims.name,
                                        claims.email,
                                        existing,
                                        claims.employeeNo,
                                        claims.department,
                                    )
                                }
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
