package kr.co.gscode.auth.security

import jakarta.servlet.DispatcherType
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.common.auth.PlatformJwt
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.springframework.web.filter.CorsFilter

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(AuthProperties::class)
class SecurityConfiguration {
    @Bean
    fun corsConfigurationSource(properties: AuthProperties): CorsConfigurationSource {
        val config =
            CorsConfiguration().apply {
                allowedOrigins = properties.allowedOrigins
                allowedMethods = listOf("GET", "POST", "PATCH", "DELETE", "OPTIONS")
                allowedHeaders = listOf("Authorization", "Content-Type", "X-CSRF-Protection")
                allowCredentials = true
                maxAge = 600
            }
        return UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/api/**", config) }
    }

    @Bean
    @Order(2)
    fun securityFilterChain(
        http: HttpSecurity,
        properties: AuthProperties,
        errors: SecurityErrors,
        @Qualifier("corsConfigurationSource") cors: CorsConfigurationSource,
    ): SecurityFilterChain {
        val converter = PlatformJwt.authenticationConverter()
        http
            .cors { it.configurationSource(cors) }
            // API는 Bearer만 인증하며, 쿠키 인증 API는 별도 필터로 CSRF를 차단합니다.
            .csrf { it.disable() }
            .addFilterAfter(RefreshCsrfFilter(properties, errors), CorsFilter::class.java)
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .requestCache { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it
                    // 다른 체인이 낸 오류(sendError)를 원래 상태 코드로 응답하도록 오류 처리([ErrorResponseController])는 인증하지 않습니다.
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/actuator/health/**", "/api/v1/auth/sso/login", "/api/v1/auth/sso/providers")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/v1/auth/refresh", "/api/v1/auth/browser-token", "/api/v1/auth/logout")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/v1/users/me")
                    .authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/v1/users", "/api/v1/users/*")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PATCH, "/api/v1/users/*/role", "/api/v1/users/*/project-limit")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/v1/auth/service-tokens")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .authenticated()
            }.exceptionHandling {
                it
                    .authenticationEntryPoint { _, response, _ ->
                        response.setHeader("WWW-Authenticate", "Bearer")
                        errors.write(response, 401, "ERR-COMMON-02", "인증이 필요합니다.")
                    }.accessDeniedHandler { _, response, _ ->
                        errors.write(response, 403, "ERR-COMMON-03", "접근 권한이 없습니다.")
                    }
            }.oauth2ResourceServer {
                it
                    .jwt { jwt -> jwt.jwtAuthenticationConverter(converter) }
                    .authenticationEntryPoint { _, response, _ ->
                        response.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                        errors.write(response, 401, "ERR-AUTH-03", "유효하지 않은 토큰입니다.")
                    }
            }
        return http.build()
    }
}
