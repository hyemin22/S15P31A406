package kr.co.gscode.deployment.global.auth

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierConfiguration
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.json.JsonMapper

/**
 * local이 아닌 환경의 인증입니다. [PUBLIC_PATHS]를 뺀 모든 요청은 인증 서버가 발급한 플랫폼 JWT(`Authorization: Bearer`)가 있어야 하고,
 * 관리자 API([ADMIN_PATH])는 토큰의 역할이 관리자여야 합니다. 요청 본문을 검증하기 전에 막으므로 관리자가 아니면 항상 403입니다.
 * 서명·클레임만 확인하고, 로그아웃·만료 세션의 차단은 앞단(ALB)에서 인증 서버가 맡습니다.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!local")
@Import(PlatformJwtVerifierConfiguration::class)
class JwtSecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        jsonMapper: JsonMapper,
    ): SecurityFilterChain {
        val errors = SecurityErrorWriter(jsonMapper)
        return http
            .commonSettings()
            .authorizeHttpRequests {
                it
                    .requestMatchers(*PUBLIC_PATHS)
                    .permitAll()
                    .requestMatchers(ADMIN_PATH)
                    .hasRole(PlatformRole.ADMIN.name)
                    .anyRequest()
                    .authenticated()
            }.oauth2ResourceServer {
                it.jwt { jwt -> jwt.jwtAuthenticationConverter(PlatformJwt.authenticationConverter()) }
                it.authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) }
            }.exceptionHandling {
                it
                    .authenticationEntryPoint { _, response, _ -> errors.write(response, ErrorCode.UNAUTHORIZED) }
                    .accessDeniedHandler { _, response, _ -> errors.write(response, ErrorCode.FORBIDDEN) }
            }.build()
    }

    private companion object {
        /** 관리자만 부르는 API입니다. 서비스도 DB의 현재 역할로 한 번 더 확인합니다. */
        const val ADMIN_PATH = "/api/v1/admin/**"

        /** 토큰 없이 열어 두는 주소입니다. 헬스체크·메트릭 수집, API 문서, 웹훅(시크릿 토큰 헤더로 따로 인증)입니다. */
        val PUBLIC_PATHS =
            arrayOf(
                "/actuator/health/**",
                "/actuator/info",
                "/actuator/prometheus",
                "/swagger-ui.html",
                "/swagger-ui/**",
                "/v3/api-docs/**",
                "/api/v1/webhooks/**",
            )
    }
}

/**
 * local 프로필의 임시 인증입니다. 인증 서버에서 토큰을 받을 수 없는 동안(Azure 연동 전) 모든 요청을 통과시키고,
 * 요청한 회원은 [HeaderCurrentMemberProvider]가 `X-Member-Id` 헤더로 찾습니다.
 */
@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalSecurityConfiguration {
    @Bean
    fun localSecurityFilterChain(http: HttpSecurity): SecurityFilterChain =
        http
            .commonSettings()
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .build()
}

/** API는 Bearer 토큰만 쓰므로 세션·쿠키·폼 로그인을 끕니다. */
private fun HttpSecurity.commonSettings(): HttpSecurity =
    csrf { it.disable() }
        .formLogin { it.disable() }
        .httpBasic { it.disable() }
        .logout { it.disable() }
        .requestCache { it.disable() }
        .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }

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
