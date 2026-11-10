package kr.co.gscode.common.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ResourceLoader
import org.springframework.security.oauth2.jwt.JwtDecoder

/**
 * 인증 서버가 발급한 토큰을 검증하는 쪽(배포·운영 모듈)의 설정입니다.
 * 값은 인증 서버와 같은 환경 변수(`AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE`, `AUTH_JWT_PUBLIC_KEY_LOCATION`)로 넣습니다.
 */
@ConfigurationProperties("gscode.auth.jwt")
data class PlatformJwtVerifierProperties(
    val issuer: String = "",
    val audience: String = "",
    /** [audience] 밖에 더 받을 토큰 대상입니다. 배포 플랫폼만 MCP 연결 토큰의 대상(`MCP_RESOURCE_URL`)을 넣습니다(ADR 0020). */
    val additionalAudiences: List<String> = emptyList(),
    /** 인증 서버 서명키의 공개키(X.509 PEM) 위치입니다. 예: `file:/etc/gscode/jwt-public.pem` */
    val publicKeyLocation: String = "",
)

/**
 * 플랫폼 JWT를 서명·클레임만으로 검증하는 [JwtDecoder]를 등록합니다. 앱에서 `@Import`해서 씁니다.
 * Redis 세션·폐기 목록은 확인하지 않습니다. 플랫폼 API 앞단(ALB·Gateway)에도 세션 확인이 없으므로,
 * 로그아웃·세션 폐기(역할 변경, MCP 연결 해제 포함)된 액세스 토큰도 만료(최대 15분)까지 통과합니다.
 * 현재 위험과 후속안은 [ADR 0008](docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md) 「현재 상태」에 있습니다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PlatformJwtVerifierProperties::class)
class PlatformJwtVerifierConfiguration {
    @Bean
    fun platformJwtDecoder(
        properties: PlatformJwtVerifierProperties,
        resources: ResourceLoader,
    ): JwtDecoder {
        require(properties.publicKeyLocation.isNotBlank()) {
            "JWT 공개키 위치(gscode.auth.jwt.public-key-location, AUTH_JWT_PUBLIC_KEY_LOCATION)를 설정해야 합니다."
        }
        val publicKey = PlatformJwt.readPublicKey(resources.getResource(properties.publicKeyLocation).inputStream)
        return PlatformJwt.decoder(
            publicKey,
            properties.issuer,
            properties.audience,
            additionalAudiences = properties.additionalAudiences,
        )
    }
}
