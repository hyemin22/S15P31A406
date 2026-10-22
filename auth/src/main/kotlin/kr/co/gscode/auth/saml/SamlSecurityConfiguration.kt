package kr.co.gscode.auth.saml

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
import org.springframework.security.saml2.core.Saml2Error
import org.springframework.security.saml2.provider.service.authentication.Saml2AssertionAuthentication
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationException
import org.springframework.security.saml2.provider.service.registration.InMemoryRelyingPartyRegistrationRepository
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrationRepository
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrations
import org.springframework.security.saml2.provider.service.web.DefaultRelyingPartyRegistrationResolver
import org.springframework.security.saml2.provider.service.web.HttpSessionSaml2AuthenticationRequestRepository
import org.springframework.security.saml2.provider.service.web.Saml2AuthenticationTokenConverter
import org.springframework.security.saml2.provider.service.web.authentication.OpenSaml5AuthenticationRequestResolver
import org.springframework.security.saml2.provider.service.web.authentication.Saml2AuthenticationRequestResolver
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.NullSecurityContextRepository
import org.springframework.transaction.TransactionException

@Configuration
@ConditionalOnProperty(name = ["auth.saml.enabled"], havingValue = "true")
class SamlSecurityConfiguration {
    @Bean
    fun authenticationRequestRepository(flows: AppLoginFlowRepository): HttpSessionSaml2AuthenticationRequestRepository =
        ConcurrentSamlRequestRepository(flows)

    @Bean
    fun relyingPartyRegistrationRepository(properties: SamlProperties): RelyingPartyRegistrationRepository {
        val registration =
            RelyingPartyRegistrations
                .fromMetadataLocation(properties.metadataLocation)
                .registrationId("azure")
                .entityId(properties.entityId)
                .assertionConsumerServiceLocation(properties.acsUrl)
                .build()
        return InMemoryRelyingPartyRegistrationRepository(registration)
    }

    /** 플랫폼에서 로그아웃해도 IdP 세션은 남으므로, ForceAuthn으로 로그인할 때마다 IdP가 계정을 다시 확인하게 합니다. */
    @Bean
    fun authenticationRequestResolver(
        registrations: RelyingPartyRegistrationRepository,
        properties: SamlProperties,
    ): Saml2AuthenticationRequestResolver =
        OpenSaml5AuthenticationRequestResolver(registrations).apply {
            setAuthnRequestCustomizer { it.authnRequest.isForceAuthn = properties.forceAuthn }
        }

    @Bean
    @Order(1)
    fun samlFilterChain(
        http: HttpSecurity,
        registrations: RelyingPartyRegistrationRepository,
        properties: SamlProperties,
        browser: AuthProperties,
        sessions: SessionService,
        cookies: RefreshCookies,
        browserCookies: BrowserCookies,
        appAccess: AppAccessService,
        errors: SecurityErrors,
        appErrors: AppAccessErrors,
        requests: HttpSessionSaml2AuthenticationRequestRepository,
        requestResolver: Saml2AuthenticationRequestResolver,
    ): SecurityFilterChain {
        val converter =
            Saml2AuthenticationTokenConverter(DefaultRelyingPartyRegistrationResolver(registrations)).apply {
                setAuthenticationRequestRepository(requests)
            }
        http
            .securityMatcher("/saml2/**", "/api/v1/auth/sso/acs")
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            // ACS는 서명된 응답과 브라우저 세션에 보관한 요청으로 검증합니다.
            .csrf { it.ignoringRequestMatchers("/api/v1/auth/sso/acs") }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED) }
            .securityContext { it.securityContextRepository(NullSecurityContextRepository()) }
            .requestCache { it.disable() }
            .addFilterBefore(
                SamlStartFilter(requests as ConcurrentSamlRequestRepository, browserCookies, appErrors),
                org.springframework.security.saml2.provider.service.web.Saml2WebSsoAuthenticationRequestFilter::class.java,
            ).saml2Login {
                it
                    .relyingPartyRegistrationRepository(registrations)
                    .authenticationRequestResolver(requestResolver)
                    .loginProcessingUrl("/api/v1/auth/sso/acs")
                    .authenticationConverter { request ->
                        if (request.method != "POST" || (requests as ConcurrentSamlRequestRepository).claim(request) == null) {
                            throw Saml2AuthenticationException(Saml2Error("invalid_response", "시작한 로그인 요청이 없습니다."))
                        }
                        converter.convert(request)
                    }.successHandler { request, response, authentication ->
                        try {
                            val principal = (authentication as Saml2AssertionAuthentication).credentials

                            fun attribute(
                                key: String,
                                maxLength: Int,
                            ): String {
                                val values = principal.getAttribute<Any>(key)
                                val value = values?.singleOrNull() as? String
                                if (value.isNullOrBlank() || value.length > maxLength) {
                                    throw Saml2AuthenticationException(Saml2Error("invalid_response", "필수 사용자 속성이 없습니다."))
                                }
                                return value
                            }
                            val httpSession = request.getSession(true)
                            val grant =
                                synchronized(httpSession) {
                                    val existing =
                                        httpSession.getAttribute(ConcurrentSamlRequestRepository.BROWSER_TOKEN) as? String
                                            ?: browserCookies.read(request)
                                    sessions
                                        .browserLogin(
                                            attribute(properties.subjectAttribute, 255),
                                            attribute(properties.nameAttribute, 100),
                                            attribute(properties.emailAttribute, 255),
                                            attribute(properties.employeeNumberAttribute, 50),
                                            existing,
                                        ).also { httpSession.setAttribute(ConcurrentSamlRequestRepository.BROWSER_TOKEN, it.browserToken) }
                                }
                            request.changeSessionId()
                            cookies.set(response, grant)
                            response.setHeader("Cache-Control", "no-store")
                            val appState = request.getAttribute(ConcurrentSamlRequestRepository.APP_STATE) as? String
                            // 앱 복귀 주소는 서버가 저장한 일회용 흐름에서만 가져옵니다.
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
                        } catch (_: TransactionException) {
                            request.getSession(false)?.invalidate()
                            errors.write(response, 503, "ERR-AUTH-04", "인증 저장소를 사용할 수 없습니다.")
                        } catch (_: org.springframework.security.core.AuthenticationException) {
                            errors.write(response, 401, "ERR-AUTH-01", "SSO 인증 응답이 유효하지 않습니다.")
                        }
                    }.failureHandler { request, response, _ ->
                        requests.removeAuthenticationRequest(request, response)
                        errors.write(response, 401, "ERR-AUTH-01", "SSO 인증 응답이 유효하지 않습니다.")
                    }
            }
        return http.build()
    }
}
