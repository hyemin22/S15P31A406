package kr.co.gscode.management.global.config

import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierConfiguration
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.management.global.auth.MetricsTargetsProperties
import kr.co.gscode.management.global.auth.MetricsTargetsTokenDecoder
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.core.io.ResourceLoader
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.web.SecurityFilterChain

/**
 * 플랫폼 JWT 연결입니다. 권한 규칙은 운영 관리 API를 만들 때 정하므로, 지금은 모든 요청을 통과시킵니다.
 * 공개키를 설정하면 `Authorization: Bearer` 토큰을 공통 모듈(common/auth-token) 규칙으로 검증하고,
 * 토큰의 사용자 정보(회원 ID·역할)를 `PlatformPrincipal.from(jwt)`로 읽을 수 있게 SecurityContext에 둡니다.
 *
 * 지표 수집 대상 목록(`/internal/v1/metrics` 아래 경로)만은 플랫폼 JWT가 아니라 계측 전용 JWT로 엽니다(S15P31A406-178).
 * 이 경로의 체인을 먼저 두어, 플랫폼 JWT 체인이 계측 토큰을 검증하다 거절하지 않게 합니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PlatformJwtVerifierProperties::class)
class SecurityConfig {
    @Bean
    @Order(1)
    fun metricsTargetsSecurityFilterChain(
        http: HttpSecurity,
        jwtProperties: PlatformJwtVerifierProperties,
        metricsProperties: MetricsTargetsProperties,
        resources: ResourceLoader,
    ): SecurityFilterChain {
        val metricsTargetsTokenDecoder = MetricsTargetsTokenDecoder(jwtProperties, metricsProperties, resources)
        http
            .securityMatcher("/internal/v1/metrics/**")
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.anyRequest().authenticated() }
            .oauth2ResourceServer { it.jwt { jwt -> jwt.decoder(metricsTargetsTokenDecoder) } }
        return http.build()
    }

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        jwtDecoder: ObjectProvider<JwtDecoder>,
    ): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.anyRequest().permitAll() }
        jwtDecoder.ifAvailable?.let { decoder ->
            http.oauth2ResourceServer {
                it.jwt { jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(PlatformJwt.authenticationConverter()) }
            }
        }
        return http.build()
    }
}

/** 공개키 위치(`AUTH_JWT_PUBLIC_KEY_LOCATION`)를 설정했을 때만 토큰 검증 설정을 켭니다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'\${gscode.auth.jwt.public-key-location:}' != ''")
@Import(PlatformJwtVerifierConfiguration::class)
class PlatformJwtConfig
