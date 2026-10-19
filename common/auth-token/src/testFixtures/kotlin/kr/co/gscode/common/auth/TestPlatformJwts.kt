package kr.co.gscode.common.auth

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * 테스트용 플랫폼 JWT 발급기입니다. 테스트를 실행할 때마다 RSA 키를 새로 만들므로 저장소에 키를 두지 않습니다.
 * 앱 테스트는 [publicKeyLocation]을 `gscode.auth.jwt.public-key-location`에, [ISSUER]·[AUDIENCE]를 같은 접두어의 설정에 넣습니다.
 */
object TestPlatformJwts {
    const val ISSUER = "https://auth.test.gscode"
    const val AUDIENCE = "gscode-platform-test"

    private val signingKey: RSAKey =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().let {
            RSAKey.Builder(it.public as RSAPublicKey).privateKey(it.private as RSAPrivateKey).build()
        }
    private val encoder = NimbusJwtEncoder(ImmutableJWKSet(JWKSet(signingKey)))

    val publicKey: RSAPublicKey = signingKey.toRSAPublicKey()

    /** 공개키를 PEM 파일로 써 둔 위치(`file:...`)입니다. */
    val publicKeyLocation: String by lazy {
        val pem =
            "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(publicKey.encoded) +
                "\n-----END PUBLIC KEY-----\n"
        val file: Path = Files.createTempFile("gscode-test-jwt-", ".pem").also { it.toFile().deleteOnExit() }
        Files.writeString(file, pem)
        file.toUri().toString()
    }

    /** 인증 서버가 발급하는 것과 같은 모양의 액세스 토큰입니다. [customize]로 클레임을 바꿔 잘못된 토큰도 만들 수 있습니다. */
    fun accessToken(
        memberId: Long,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
        expiresIn: Duration = Duration.ofMinutes(15),
        customize: JwtClaimsSet.Builder.() -> Unit = {},
    ): String {
        val now = Instant.now()
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(ISSUER)
                .subject(memberId.toString())
                .audience(listOf(AUDIENCE))
                .issuedAt(now)
                .expiresAt(now.plus(expiresIn))
                .id(UUID.randomUUID().toString())
                .claim(PlatformClaims.SESSION_ID, UUID.randomUUID().toString())
                .claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_ACCESS)
                .claim(PlatformClaims.ROLES, roles.map { it.name }.sorted())
                .apply(customize)
                .build()
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).tokenValue
    }

    /** `Authorization` 헤더 값입니다. */
    fun bearer(
        memberId: Long,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): String = "Bearer ${accessToken(memberId, roles)}"
}
