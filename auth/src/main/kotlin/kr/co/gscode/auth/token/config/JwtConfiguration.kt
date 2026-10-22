package kr.co.gscode.auth.token.config

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.service.AccessTokenBlocklist
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformPrincipal
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.io.ResourceLoader
import org.springframework.dao.DataAccessException
import org.springframework.security.converter.RsaKeyConverters
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock

@Configuration
@EnableConfigurationProperties(JwtProperties::class)
class JwtConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /**
     * 액세스·리프레시 JWT 서명 키입니다. 키 위치를 설정하면 그 키를 읽습니다.
     * local은 키 위치가 없으면 실행할 때마다 새 키를 만듭니다. 배포·운영 서버와 키를 공유하려면 local에서도 키 위치를 설정합니다.
     */
    @Bean
    fun signingKey(
        properties: JwtProperties,
        resources: ResourceLoader,
        environment: Environment,
    ): RSAKey {
        val configured = properties.publicKeyLocation.isNotBlank() || properties.privateKeyLocation.isNotBlank()
        if (!configured && environment.matchesProfiles("local")) {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return RSAKey
                .Builder(pair.public as RSAPublicKey)
                .privateKey(pair.private as RSAPrivateKey)
                .build()
        }
        require(properties.publicKeyLocation.isNotBlank() && properties.privateKeyLocation.isNotBlank()) {
            "JWT 공개키·개인키 위치를 함께 설정해야 합니다. 로컬 외 환경에서는 필수입니다."
        }
        val publicKey =
            resources.getResource(properties.publicKeyLocation).inputStream.use {
                requireNotNull(RsaKeyConverters.x509().convert(it))
            }
        val privateKey =
            resources.getResource(properties.privateKeyLocation).inputStream.use {
                requireNotNull(RsaKeyConverters.pkcs8().convert(it))
            }
        require(publicKey.modulus == privateKey.modulus) { "JWT 공개키와 개인키가 일치하지 않습니다." }
        require(publicKey.modulus.bitLength() >= 2048) { "RSA 키는 2048비트 이상이어야 합니다." }
        return RSAKey.Builder(publicKey).privateKey(privateKey).build()
    }

    @Bean
    fun jwtEncoder(key: RSAKey): JwtEncoder = NimbusJwtEncoder(ImmutableJWKSet(JWKSet(key)))

    /**
     * 액세스 토큰 디코더입니다. 서명·발급자·만료·클레임 규칙은 공통 모듈([PlatformJwt])과 같고,
     * 인증 서버는 Redis의 세션 유효성과 폐기 목록을 더 확인해 로그아웃한 토큰을 바로 막습니다.
     */
    @Bean
    fun jwtDecoder(
        key: RSAKey,
        properties: JwtProperties,
        sessions: SessionService,
        blocklist: AccessTokenBlocklist,
    ): JwtDecoder {
        val sessionValidator =
            OAuth2TokenValidator<Jwt> { jwt ->
                val principal = PlatformPrincipal.fromOrNull(jwt)
                val active =
                    principal != null &&
                        try {
                            sessions.isActive(principal.sessionId, principal.memberId) && !blocklist.contains(principal.tokenId)
                        } catch (_: DataAccessException) {
                            false
                        }
                if (active) {
                    OAuth2TokenValidatorResult.success()
                } else {
                    OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "세션이 유효하지 않습니다.", null))
                }
            }
        return PlatformJwt.decoder(key.toRSAPublicKey(), properties.issuer, properties.audience, sessionValidator)
    }
}
