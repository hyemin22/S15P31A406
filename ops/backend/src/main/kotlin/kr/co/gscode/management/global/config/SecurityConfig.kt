package kr.co.gscode.management.global.config

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierConfiguration
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.management.global.auth.MetricsTargetsProperties
import kr.co.gscode.management.global.auth.MetricsTargetsTokenDecoder
import kr.co.gscode.management.global.auth.OpsInternalApiProperties
import kr.co.gscode.management.global.auth.OpsInternalTokenDecoder
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.core.io.ResourceLoader
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.json.JsonMapper

/**
 * 플랫폼 JWT 연결입니다. 공개키를 설정하면 `Authorization: Bearer` 토큰을 공통 모듈(common/auth-token) 규칙으로 검증하고,
 * 토큰의 사용자 정보(회원 ID·역할)를 `PlatformPrincipal.from(jwt)`로 읽을 수 있게 SecurityContext에 둡니다.
 *
 * 운영 관리 화면이 부르는 관리자 API([ADMIN_PATH])는 토큰의 역할이 관리자여야 합니다(S15P31A406-262). 토큰이 없으면 401, 관리자가 아니면 403입니다.
 * 나머지 API([API_PATH], 현업자도 부르는 `/api/v1/services` 아래의 상태·연장·재시작, `/api/v1/notifications` 아래 등)도 유효한 토큰이 있어야 합니다.
 * 필터에서 먼저 거절하므로, 토큰 없는 요청은 요청 파라미터를 바인딩·검증하기 전에 401을 받고 파라미터 형식이 드러나지 않습니다(S15P31A406-576).
 * 역할별 권한은 각 서비스가 확인하고, 관리자 API의 서비스도 DB의 현재 역할로 한 번 더 확인합니다.
 * `/api` 밖(헬스체크·API 문서)은 이 체인에서 막지 않습니다. 공개키가 없는 로컬 모드(`X-Member-Id` 헤더)는 토큰이 없으므로 서비스의 확인만 씁니다.
 *
 * 지표 수집 대상 목록(`/internal/v1/metrics` 아래 경로)만은 플랫폼 JWT가 아니라 계측 전용 JWT로 엽니다(S15P31A406-178).
 * 이 경로의 체인을 먼저 두어, 플랫폼 JWT 체인이 계측 토큰을 검증하다 거절하지 않게 합니다.
 * 배포 플랫폼이 부르는 앱 로그(`/internal/v1/apps` 아래 경로, INT-06)도 같은 방식으로 배포 플랫폼 내부 호출 JWT로만 엽니다(ADR 0036).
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
    @Order(2)
    fun internalApiSecurityFilterChain(
        http: HttpSecurity,
        jwtProperties: PlatformJwtVerifierProperties,
        internalProperties: OpsInternalApiProperties,
        resources: ResourceLoader,
        jsonMapper: JsonMapper,
    ): SecurityFilterChain {
        val decoder = OpsInternalTokenDecoder(jwtProperties, internalProperties, resources)
        val errors = SecurityErrorWriter(jsonMapper)
        http
            .securityMatcher("/internal/v1/apps/**")
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.anyRequest().authenticated() }
            .oauth2ResourceServer {
                it.jwt { jwt -> jwt.decoder(decoder) }
                it.authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) }
            }.exceptionHandling { it.authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) } }
        return http.build()
    }

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        jwtDecoder: ObjectProvider<JwtDecoder>,
        jsonMapper: JsonMapper,
    ): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
        val decoder = jwtDecoder.ifAvailable
        if (decoder == null) {
            http.authorizeHttpRequests { it.anyRequest().permitAll() }
            return http.build()
        }
        val errors = SecurityErrorWriter(jsonMapper)
        http
            .authorizeHttpRequests {
                it
                    .requestMatchers(ADMIN_PATH)
                    .hasRole(PlatformRole.ADMIN.name)
                    .requestMatchers(API_PATH)
                    .authenticated()
                    .anyRequest()
                    .permitAll()
            }.oauth2ResourceServer {
                it.jwt { jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(PlatformJwt.authenticationConverter()) }
                it.authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) }
            }.exceptionHandling {
                it
                    .authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) }
                    .accessDeniedHandler { _, response, _ -> errors.write(response, ErrorCode.FORBIDDEN) }
            }
        return http.build()
    }

    private companion object {
        /** 운영 관리 화면이 부르는 관리자 API입니다. */
        const val ADMIN_PATH = "/api/v1/admin/**"

        /** 화면·배포 포털이 플랫폼 JWT로 부르는 API 전체입니다. 토큰 없이 부르는 `/api` 경로는 없습니다. */
        const val API_PATH = "/api/**"
    }
}

/** 보안 필터에서 막힌 요청도 API 명세의 오류 형식(`{ "error": ... }`)으로 응답합니다. */
private class SecurityErrorWriter(
    private val jsonMapper: JsonMapper,
) {
    fun write(
        response: HttpServletResponse,
        errorCode: ErrorCode,
    ) {
        response.status = errorCode.status.value()
        if (errorCode == ErrorCode.UNAUTHORIZED) response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(jsonMapper.writeValueAsString(ErrorResponse.of(errorCode)))
    }
}

/** 공개키 위치(`AUTH_JWT_PUBLIC_KEY_LOCATION`)를 설정했을 때만 토큰 검증 설정을 켭니다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'\${gscode.auth.jwt.public-key-location:}' != ''")
@Import(PlatformJwtVerifierConfiguration::class)
class PlatformJwtConfig
