package kr.co.gscode.auth.instrumentation

import com.nimbusds.jose.jwk.RSAKey
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.UUID

@ConfigurationProperties("auth.instrumentation-token")
data class InstrumentationTokenProperties(
    val timeToLive: Duration = Duration.ofDays(90),
) {
    init {
        require(timeToLive.seconds >= 1 && timeToLive <= InstrumentationJwt.MAX_TIME_TO_LIVE) {
            "계측 JWT 유효기간은 1초 이상 365일 이하여야 합니다."
        }
    }
}

@Configuration
@EnableConfigurationProperties(InstrumentationTokenProperties::class)
class InstrumentationTokenConfiguration

@Service
class InstrumentationTokenIssuer(
    private val encoder: JwtEncoder,
    private val jwtProperties: JwtProperties,
    private val properties: InstrumentationTokenProperties,
    private val clock: Clock,
) {
    fun issue(purpose: InstrumentationPurpose): Jwt {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(jwtProperties.issuer)
                .subject(purpose.subject)
                .audience(listOf(purpose.audience))
                .issuedAt(now)
                .expiresAt(now.plus(properties.timeToLive))
                .id(UUID.randomUUID().toString())
                .claim("token_use", InstrumentationJwt.TOKEN_USE)
                .claim("scope", purpose.scope)
                .build()
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
    }
}

@Service
class AppInstrumentationTokens(
    key: RSAKey,
    jwtProperties: JwtProperties,
    clock: Clock,
    private val properties: AppAccessProperties,
) {
    private val decoders =
        InstrumentationPurpose.entries.associateWith {
            InstrumentationJwt.decoder(key.toRSAPublicKey(), jwtProperties.issuer, it, clock)
        }

    fun authorize(
        authorization: String?,
        method: String,
        path: String,
        query: String?,
    ) {
        val purpose =
            when (path) {
                "/actuator/health" -> InstrumentationPurpose.HEALTH_CHECK
                "/actuator/prometheus" -> InstrumentationPurpose.PROMETHEUS
                else -> throw AppAccessFailure(401)
            }
        if (method != "GET" || query != null || authorization == null || !authorization.startsWith("Bearer ", ignoreCase = true)) {
            throw AppAccessFailure(401)
        }
        val current =
            if (purpose ==
                InstrumentationPurpose.HEALTH_CHECK
            ) {
                properties.serviceTokens.healthCheck
            } else {
                properties.serviceTokens.prometheus
            }
        try {
            InstrumentationJwt.authenticate(decoders.getValue(purpose), authorization.substring(7), current)
        } catch (_: JwtException) {
            throw AppAccessFailure(401)
        }
    }
}
