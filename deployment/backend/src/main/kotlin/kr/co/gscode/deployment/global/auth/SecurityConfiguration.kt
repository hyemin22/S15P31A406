package kr.co.gscode.deployment.global.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierConfiguration
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.core.io.ResourceLoader
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.json.JsonMapper

/**
 * local이 아닌 환경의 인증입니다. `/internal/` 하위는 ops 서비스 JWT로, [PUBLIC_PATHS]를 뺀 나머지는 플랫폼 JWT로 인증합니다.
 * 관리자 API([ADMIN_PATH])는 토큰의 역할이 관리자여야 합니다. 요청 본문을 검증하기 전에 막으므로 관리자가 아니면 항상 403입니다.
 * 서명·클레임만 확인합니다. 앞단(ALB·Gateway)에도 세션 확인이 없어, 로그아웃·폐기된 세션의 토큰도 만료(최대 5분)까지 통과합니다
 * ([ADR 0008](docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md) 「현재 상태」).
 *
 * AI 도구의 MCP 연결 토큰(대상 `gscode.mcp.resource`)도 같은 방식으로 받습니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 * 401에는 보호 자원 메타데이터 주소를 붙이고, 메타데이터(`/.well-known/oauth-protected-resource/mcp`)는 인증 서버를 인가 서버로 알립니다.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!local")
@Import(PlatformJwtVerifierConfiguration::class)
@EnableConfigurationProperties(DeploymentInternalTokenProperties::class)
class JwtSecurityConfiguration {
    @Bean
    @Order(1)
    fun internalApiSecurityFilterChain(
        http: HttpSecurity,
        jsonMapper: JsonMapper,
        jwt: PlatformJwtVerifierProperties,
        properties: DeploymentInternalTokenProperties,
        resources: ResourceLoader,
    ): SecurityFilterChain {
        val decoder = DeploymentInternalTokenDecoder(jwt, properties, resources)
        val errors = SecurityErrorWriter(jsonMapper)
        return http
            .securityMatcher("/internal/**")
            .commonSettings()
            .authorizeHttpRequests { it.anyRequest().authenticated() }
            .oauth2ResourceServer {
                it.jwt { config -> config.decoder(decoder) }
                it.authenticationEntryPoint { request, response, _ -> errors.write(request, response, ErrorCode.UNAUTHORIZED) }
            }.exceptionHandling {
                it
                    .authenticationEntryPoint { request, response, _ -> errors.write(request, response, ErrorCode.UNAUTHORIZED) }
                    .accessDeniedHandler { request, response, _ -> errors.write(request, response, ErrorCode.FORBIDDEN) }
            }.build()
    }

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        jsonMapper: JsonMapper,
        jwt: PlatformJwtVerifierProperties,
        mcp: McpResourceProperties,
        @Value("\${springdoc.api-docs.enabled:false}") apiDocsEnabled: Boolean,
    ): SecurityFilterChain {
        val errors = SecurityErrorWriter(jsonMapper, mcp)
        // API 문서는 켠 로컬 개발(bootRun)에서만 토큰 없이 엽니다. 꺼져 있으면 다른 주소처럼 토큰을 요구합니다(S15P31A406-573).
        val publicPaths = if (apiDocsEnabled) PUBLIC_PATHS + API_DOCS_PATHS else PUBLIC_PATHS
        return http
            .commonSettings()
            .authorizeHttpRequests {
                it
                    .requestMatchers(*publicPaths)
                    .permitAll()
                    .requestMatchers(ADMIN_PATH)
                    .hasRole(PlatformRole.ADMIN.name)
                    .anyRequest()
                    .authenticated()
            }.oauth2ResourceServer {
                it.jwt { decoder -> decoder.jwtAuthenticationConverter(PlatformJwt.authenticationConverter()) }
                it.authenticationEntryPoint { request, response, _ -> errors.write(request, response, ErrorCode.UNAUTHORIZED) }
                it.protectedResourceMetadata { metadata ->
                    metadata.protectedResourceMetadataCustomizer { builder ->
                        if (mcp.resource.isNotBlank()) builder.resource(mcp.resource)
                        builder
                            .authorizationServer(jwt.issuer)
                            .scope(McpResourceProperties.SCOPE)
                            .resourceName("GSCode 배포 플랫폼")
                            .tlsClientCertificateBoundAccessTokens(false)
                    }
                }
            }.exceptionHandling {
                it
                    .authenticationEntryPoint { request, response, _ -> errors.write(request, response, ErrorCode.UNAUTHORIZED) }
                    .accessDeniedHandler { request, response, _ -> errors.write(request, response, ErrorCode.FORBIDDEN) }
            }.build()
    }

    private companion object {
        /** 관리자만 부르는 API입니다. 서비스도 DB의 현재 역할로 한 번 더 확인합니다. */
        const val ADMIN_PATH = "/api/v1/admin/**"

        /** 토큰 없이 열어 두는 주소입니다. 헬스체크, 웹훅(시크릿 토큰 헤더로 따로 인증)입니다. */
        val PUBLIC_PATHS =
            arrayOf(
                "/actuator/health/**",
                "/actuator/info",
                "/api/v1/webhooks/**",
            )

        /** API 문서 주소입니다. 문서는 기본으로 꺼져 있고, 켰을 때(`springdoc.api-docs.enabled=true`)만 토큰 없이 엽니다. */
        val API_DOCS_PATHS =
            arrayOf(
                "/swagger-ui.html",
                "/swagger-ui/**",
                "/v3/api-docs/**",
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
    private val mcp: McpResourceProperties? = null,
) {
    fun write(
        request: HttpServletRequest,
        response: HttpServletResponse,
        errorCode: ErrorCode,
    ) {
        response.status = errorCode.status.value()
        if (errorCode == ErrorCode.UNAUTHORIZED) {
            val challenge = mcp?.let { "Bearer resource_metadata=\"${it.metadataUrl(request)}\"" } ?: "Bearer"
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge)
        }
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(jsonMapper.writeValueAsString(ErrorResponse.of(errorCode)))
    }
}
