package kr.co.gscode.common.auth

import org.springframework.security.converter.RsaKeyConverters
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import java.io.InputStream
import java.security.interfaces.RSAPublicKey
import java.time.Duration

/**
 * 플랫폼 액세스 토큰의 클레임 규칙을 확인합니다.
 * `jti`·`sid`는 UUID, `sub`는 양수 회원 ID, `token_use`는 `access`, `aud`에 [audiences] 중 하나가 있고, `roles`는 [PlatformRole]이어야 합니다.
 * 서명·발급자·만료는 [PlatformJwt.decoder]가 함께 확인합니다.
 */
class PlatformAccessTokenValidator(
    private val audiences: Set<String>,
) : OAuth2TokenValidator<Jwt> {
    constructor(audience: String) : this(setOf(audience))

    override fun validate(token: Jwt): OAuth2TokenValidatorResult {
        val valid =
            token.getClaimAsString(PlatformClaims.TOKEN_USE) == PlatformClaims.TOKEN_USE_ACCESS &&
                token.audience.orEmpty().any { it in audiences } &&
                token.issuedAt != null &&
                PlatformPrincipal.fromOrNull(token) != null
        return if (valid) OAuth2TokenValidatorResult.success() else INVALID
    }

    private companion object {
        val INVALID: OAuth2TokenValidatorResult =
            OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "필수 토큰 정보가 유효하지 않습니다.", null))
    }
}

/** 인증 서버와 배포·운영 모듈이 같은 방식으로 플랫폼 JWT를 검증하도록 묶은 도구입니다. */
object PlatformJwt {
    /**
     * RS256 서명, 발급자(`iss`), 만료(`exp`, 시계 오차 허용 없음), [PlatformAccessTokenValidator]를 확인하는 디코더입니다.
     * 인증 서버는 [additionalValidators]로 Redis 세션·폐기 목록 검사를 더합니다.
     * [additionalAudiences]는 [audience] 밖에 더 받을 대상입니다. 배포 플랫폼은 MCP 연결 토큰의 대상(`<배포 플랫폼 주소>/mcp`, ADR 0020)을 넣습니다.
     */
    fun decoder(
        publicKey: RSAPublicKey,
        issuer: String,
        audience: String,
        vararg additionalValidators: OAuth2TokenValidator<Jwt>,
        additionalAudiences: Collection<String> = emptyList(),
    ): JwtDecoder {
        require(issuer.isNotBlank()) { "JWT issuer가 필요합니다." }
        require(audience.isNotBlank()) { "JWT audience가 필요합니다." }
        val audiences = setOf(audience) + additionalAudiences.filter { it.isNotBlank() }
        return NimbusJwtDecoder
            .withPublicKey(publicKey)
            .signatureAlgorithm(SignatureAlgorithm.RS256)
            .build()
            .apply {
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        listOf(
                            JwtTimestampValidator(Duration.ZERO),
                            JwtIssuerValidator(issuer),
                            PlatformAccessTokenValidator(audiences),
                        ) + additionalValidators,
                    ),
                )
            }
    }

    /** `roles` 클레임을 `ROLE_DEVELOPER`처럼 Spring Security 권한으로 바꿉니다. `hasRole("ADMIN")`으로 확인할 수 있습니다. */
    fun authenticationConverter(): JwtAuthenticationConverter =
        JwtAuthenticationConverter().apply {
            setJwtGrantedAuthoritiesConverter(
                JwtGrantedAuthoritiesConverter().apply {
                    setAuthoritiesClaimName(PlatformClaims.ROLES)
                    setAuthorityPrefix("ROLE_")
                },
            )
        }

    /** X.509 PEM(`-----BEGIN PUBLIC KEY-----`) 공개키를 읽습니다. 2048비트보다 짧은 키는 거부합니다. */
    fun readPublicKey(pem: InputStream): RSAPublicKey {
        val key = requireNotNull(pem.use { RsaKeyConverters.x509().convert(it) }) { "JWT 공개키를 읽을 수 없습니다." }
        require(key.modulus.bitLength() >= MIN_KEY_BITS) { "RSA 키는 ${MIN_KEY_BITS}비트 이상이어야 합니다." }
        return key
    }

    const val MIN_KEY_BITS = 2048
}
