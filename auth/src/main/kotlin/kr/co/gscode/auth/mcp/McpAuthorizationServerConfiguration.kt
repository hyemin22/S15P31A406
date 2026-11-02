package kr.co.gscode.auth.mcp

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import jakarta.servlet.http.HttpServletRequest
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.config.JwtProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.AuthenticationConverter
import org.springframework.security.web.authentication.logout.LogoutFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.web.util.UriComponentsBuilder
import java.time.Clock

/**
 * AI 코딩 도구가 배포 플랫폼 MCP에 연결할 때 쓰는 OAuth 2.1 인가 서버입니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 *
 * 1. 도구가 `/oauth2/register`로 자신을 등록합니다(사전 토큰 없는 동적 등록, 루프백 리디렉션·공개 클라이언트만).
 * 2. 도구가 브라우저로 `/oauth2/authorize`를 열면, 배포 포털의 리프레시 쿠키로 로그인한 사람을 알아봅니다. 로그인하지 않았으면 포털 로그인으로 보내고,
 *    로그인을 마치면 포털이 같은 인가 주소로 돌려보냅니다(Azure에서 돌아오는 요청에는 Strict 쿠키가 따라오지 않기 때문입니다).
 * 3. 포털의 동의 화면(`/oauth/consent`)에서 동의하면 인가 코드가 도구의 루프백 주소로 가고, 도구가 PKCE로 `/oauth2/token`에서 토큰을 받습니다.
 *
 * DB에는 연결(`agent_client_connection`)만 두고, 도구 등록·진행 중인 인가·토큰 버전은 Redis에 둡니다([McpAuthorizationService]).
 * 서명 키는 플랫폼 JWT와 같습니다. `auth.mcp.enabled=true`일 때만 켭니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "auth.mcp", name = ["enabled"], havingValue = "true")
class McpAuthorizationServerConfiguration {
    @Bean
    fun mcpClientPolicy(
        properties: McpOAuthProperties,
        clock: Clock,
    ) = McpClientPolicy(properties, clock)

    @Bean
    fun registeredClientRepository(
        store: McpClientRegistrationStore,
        policy: McpClientPolicy,
        properties: McpOAuthProperties,
    ): RegisteredClientRepository = McpRegisteredClientRepository(store, policy, properties)

    @Bean
    fun authorizationService(
        clients: RegisteredClientRepository,
        pending: McpPendingAuthorizations,
        connections: AgentClientConnectionRepository,
        connectionService: McpConnectionService,
        versions: McpTokenVersions,
        refreshTokens: McpRefreshTokens,
        registrations: McpClientRegistrationStore,
        properties: McpOAuthProperties,
        clock: Clock,
    ): OAuth2AuthorizationService =
        McpAuthorizationService(clients, pending, connections, connectionService, versions, refreshTokens, registrations, properties, clock)

    @Bean
    fun authorizationConsentService(): OAuth2AuthorizationConsentService = McpNoStoredConsentService

    /** 플랫폼 JWT와 같은 키로 서명하고, 공개키를 `/oauth2/jwks`로 내보냅니다. */
    @Bean
    fun jwkSource(signingKey: RSAKey): JWKSource<SecurityContext> = ImmutableJWKSet(JWKSet(signingKey))

    @Bean
    fun authorizationServerSettings(jwt: JwtProperties): AuthorizationServerSettings =
        AuthorizationServerSettings
            .builder()
            .issuer(jwt.issuer)
            .clientRegistrationEndpoint(REGISTRATION_PATH)
            .build()

    /** 액세스 토큰은 플랫폼 JWT 모양([McpTokenCustomizer]), 리프레시 토큰은 연결 ID·버전을 담은 JWT([McpRefreshTokenGenerator])로 만듭니다. */
    @Bean
    fun mcpTokenGenerator(
        encoder: JwtEncoder,
        members: AuthRepository,
        properties: McpOAuthProperties,
        refreshTokens: McpRefreshTokens,
    ): OAuth2TokenGenerator<*> =
        DelegatingOAuth2TokenGenerator(
            JwtGenerator(encoder).apply { setJwtCustomizer(McpTokenCustomizer(members, properties)) },
            McpRefreshTokenGenerator(refreshTokens),
        )

    @Bean
    @Order(0)
    fun mcpAuthorizationServerFilterChain(
        http: HttpSecurity,
        properties: McpOAuthProperties,
        appAccess: AppAccessProperties,
        cookies: BrowserCookies,
        sessions: SessionService,
        clients: RegisteredClientRepository,
        policy: McpClientPolicy,
    ): SecurityFilterChain {
        val server = OAuth2AuthorizationServerConfigurer()
        http
            .securityMatcher(server.endpointsMatcher)
            .with(server) { configurer ->
                configurer
                    .authorizationEndpoint { endpoint ->
                        endpoint
                            .consentPage(properties.consentPageUrl)
                            .authorizationRequestConverters { converters ->
                                converters.replaceAll { DefaultScopeAuthorizationRequestConverter(it) }
                            }.authenticationProviders { providers ->
                                providers
                                    .filterIsInstance<OAuth2AuthorizationCodeRequestAuthenticationProvider>()
                                    .forEach { it.setAuthenticationValidator(policy.authorizationRequestValidator) }
                            }
                    }.clientAuthentication { authentication ->
                        authentication
                            .authenticationConverter(PublicClientRefreshAuthentication.converter)
                            .authenticationProviders { it.add(0, PublicClientRefreshAuthentication.Provider(clients)) }
                    }.clientRegistrationEndpoint { endpoint ->
                        endpoint.openRegistrationAllowed(true).authenticationProviders { providers ->
                            providers.filterIsInstance<OAuth2ClientRegistrationAuthenticationProvider>().forEach {
                                it.setAuthenticationValidator(policy.registrationValidator)
                                it.setRegisteredClientConverter(policy.registeredClientConverter)
                            }
                        }
                    }.authorizationServerMetadataEndpoint { endpoint ->
                        endpoint.authorizationServerMetadataCustomizer { metadata ->
                            metadata
                                .scopes {
                                    it.clear()
                                    it.add(McpOAuthProperties.SCOPE)
                                }.codeChallengeMethods {
                                    it.clear()
                                    it.add("S256")
                                }.grantTypes {
                                    it.clear()
                                    it.add(AuthorizationGrantType.AUTHORIZATION_CODE.value)
                                    it.add(AuthorizationGrantType.REFRESH_TOKEN.value)
                                }.tokenEndpointAuthenticationMethods {
                                    it.clear()
                                    it.add(ClientAuthenticationMethod.NONE.value)
                                }.claims {
                                    // 리프레시 토큰을 송신자 키(DPoP)에 묶지 않으므로 DPoP를 알리지 않습니다.
                                    it.remove("dpop_signing_alg_values_supported")
                                }
                        }
                    }
            }.authorizeHttpRequests {
                it
                    .requestMatchers(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, REGISTRATION_PATH))
                    .permitAll()
                    .anyRequest()
                    .authenticated()
            }
            // 동의 제출(POST /oauth2/authorize)은 인가 요청의 state로 위조를 막고, 등록·토큰 엔드포인트는 쿠키를 쓰지 않습니다.
            .csrf { it.ignoringRequestMatchers(server.endpointsMatcher) }
            .requestCache { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .addFilterBefore(BrowserSessionAuthenticationFilter(cookies, sessions), LogoutFilter::class.java)
            .exceptionHandling {
                it.defaultAuthenticationEntryPointFor(
                    portalLoginEntryPoint(properties, appAccess),
                    PathPatternRequestMatcher.withDefaults().matcher(BrowserSessionAuthenticationFilter.AUTHORIZATION_PATH),
                )
            }
        return http.build()
    }

    /** 로그인하지 않은 사람을 포털 로그인으로 보냅니다. 돌아올 주소는 요청 Host 대신 설정한 인증 서버 주소로 만듭니다. */
    private fun portalLoginEntryPoint(
        properties: McpOAuthProperties,
        appAccess: AppAccessProperties,
    ) = AuthenticationEntryPoint { request: HttpServletRequest, response, _ ->
        val authorizeUrl =
            appAccess.authOrigin + BrowserSessionAuthenticationFilter.AUTHORIZATION_PATH + (request.queryString?.let { "?$it" } ?: "")
        val login =
            UriComponentsBuilder
                .fromUriString(properties.loginPageUrl)
                .queryParam("continue", "{continue}")
                .encode()
                .buildAndExpand(authorizeUrl)
                .toUriString()
        response.sendRedirect(login)
    }

    /** 범위를 보내지 않은 인가 요청에 `mcp` 범위를 채웁니다. MCP 클라이언트마다 범위를 보내는 방식이 달라서입니다. */
    private class DefaultScopeAuthorizationRequestConverter(
        private val delegate: AuthenticationConverter,
    ) : AuthenticationConverter {
        override fun convert(request: HttpServletRequest) =
            when (val converted = delegate.convert(request)) {
                is OAuth2AuthorizationCodeRequestAuthenticationToken ->
                    if (converted.scopes.isEmpty()) {
                        OAuth2AuthorizationCodeRequestAuthenticationToken(
                            converted.authorizationUri,
                            converted.clientId,
                            converted.principal as org.springframework.security.core.Authentication,
                            converted.redirectUri,
                            converted.state,
                            setOf(McpOAuthProperties.SCOPE),
                            converted.additionalParameters,
                        )
                    } else {
                        converted
                    }
                else -> converted
            }
    }

    companion object {
        const val REGISTRATION_PATH = "/oauth2/register"
    }
}
