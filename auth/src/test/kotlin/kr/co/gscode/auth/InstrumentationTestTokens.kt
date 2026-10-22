package kr.co.gscode.auth

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import kr.co.gscode.auth.instrumentation.InstrumentationTokenIssuer
import kr.co.gscode.auth.instrumentation.InstrumentationTokenProperties
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock

object InstrumentationTestTokens {
    val key: RSAKey =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().let {
            RSAKey.Builder(it.public as RSAPublicKey).privateKey(it.private as RSAPrivateKey).build()
        }
    val jwtProperties = JwtProperties("https://localhost:8082", "gscode-platform-local")
    val encoder = NimbusJwtEncoder(ImmutableJWKSet(JWKSet(key)))

    fun issuer(clock: Clock = Clock.systemUTC()) =
        InstrumentationTokenIssuer(encoder, jwtProperties, InstrumentationTokenProperties(), clock)

    val health: String = issuer().issue(InstrumentationPurpose.HEALTH_CHECK).tokenValue
    val prometheus: String = issuer().issue(InstrumentationPurpose.PROMETHEUS).tokenValue
}
