package kr.co.gscode.auth.instrumentation

import com.nimbusds.jose.jwk.RSAKey
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAddress
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.InvalidThumbnailCaptureTokenException
import kr.co.gscode.common.auth.ThumbnailCaptureJwt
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
    private val clock: Clock,
    private val properties: AppAccessProperties,
) {
    private val decoders =
        InstrumentationPurpose.entries.associateWith {
            InstrumentationJwt.decoder(key.toRSAPublicKey(), jwtProperties.issuer, it, clock)
        }

    /** 계측 JWT(ADR 0021)가 쓰는 정확한 두 경로입니다. 그 밖의 경로의 Bearer는 썸네일 촬영 토큰으로만 봅니다. */
    fun isInstrumentationPath(path: String) = path in INSTRUMENTATION_PATHS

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

    /**
     * 썸네일 자동 촬영(S15P31A406-261, ADR 0027)의 Playwright가 확인용 주소의 첫 화면을 그리도록, 배포 플랫폼이 발급한 촬영 토큰을 확인합니다.
     * 토큰에 적힌 앱의 확인용 호스트에서 GET·HEAD만 받습니다. 화면을 그리려면 문서·정적 파일·조회 API가 필요하므로 경로·쿼리는 제한하지 않습니다.
     * 공개 주소·다른 앱·변경 메서드, 비밀키가 없거나(기능 꺼짐) 토큰이 맞지 않으면 401입니다. 배포 상태는 호출하는 쪽이 먼저 확인합니다.
     */
    fun authorizeCapture(
        address: AppAddress,
        app: AppAccess,
        authorization: String?,
        method: String,
    ) {
        val key = properties.serviceTokens.thumbnailCaptureKey
        if (key.isEmpty() ||
            !address.development ||
            method !in setOf("GET", "HEAD") ||
            authorization == null ||
            !authorization.startsWith("Bearer ", ignoreCase = true)
        ) {
            throw AppAccessFailure(401)
        }
        val claims =
            try {
                ThumbnailCaptureJwt.verify(key, authorization.substring(7), clock)
            } catch (_: InvalidThumbnailCaptureTokenException) {
                throw AppAccessFailure(401)
            }
        if (claims.host != address.host || claims.appId != app.appId) throw AppAccessFailure(401)
    }

    private companion object {
        val INSTRUMENTATION_PATHS = setOf("/actuator/health", "/actuator/prometheus")
    }
}
