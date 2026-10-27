package kr.co.gscode.common.auth

import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.MACVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.UUID

/** 촬영 토큰이 허용하는 앱과 확인용 호스트입니다. */
data class ThumbnailCaptureClaims(
    val appId: Long,
    val host: String,
)

/** 촬영 토큰이 아니거나 서명·만료·클레임이 맞지 않습니다. 이유는 응답에 알리지 않습니다. */
class InvalidThumbnailCaptureTokenException : RuntimeException("촬영 토큰이 유효하지 않습니다.")

/**
 * 앱 썸네일 자동 촬영(S15P31A406-261) 토큰입니다([ADR 0027](docs/wiki/02-architecture/adr/0027-thumbnail-capture-token-playwright.md)).
 * 배포 플랫폼이 확인용 배포가 끝난 앱 하나의 확인용 호스트에 대해 10분짜리 토큰을 만들어 Jenkins 촬영 Job에 넘기고,
 * 인증 서버가 앱 주소의 외부 인증에서 그 호스트의 GET·HEAD만 통과시킵니다.
 *
 * - 사용자 로그인·역할과 무관하고, 플랫폼 JWT(RS256)와 다른 키(촬영 전용 HS256 비밀키)로 서명합니다. 비밀키는 배포 플랫폼과 인증 서버만 압니다.
 * - DB에 남기지 않고 1회용으로 폐기하지 않습니다. 대신 유효기간이 10분이고 호스트 하나에만 쓸 수 있습니다.
 */
object ThumbnailCaptureJwt {
    const val ISSUER = "gscode-deployment"
    const val AUDIENCE = "gscode-app-capture"
    const val SUBJECT = "thumbnail-capture"
    const val TOKEN_USE = "thumbnail_capture"
    val TIME_TO_LIVE: Duration = Duration.ofMinutes(10)

    /** HS256 비밀키의 최소 길이(256비트)입니다. `openssl rand -base64 48`처럼 만든 값을 씁니다. */
    const val MIN_KEY_BYTES = 32

    fun requireValidKey(key: String) {
        require(key.toByteArray(Charsets.UTF_8).size >= MIN_KEY_BYTES) { "촬영 토큰 비밀키는 32바이트 이상이어야 합니다." }
        require(key.none { it.isWhitespace() }) { "촬영 토큰 비밀키에 공백·개행이 있으면 안 됩니다." }
    }

    fun issue(
        key: String,
        appId: Long,
        host: String,
        clock: Clock = Clock.systemUTC(),
    ): String {
        requireValidKey(key)
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(SUBJECT)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(TIME_TO_LIVE)))
                .jwtID(UUID.randomUUID().toString())
                .claim("token_use", TOKEN_USE)
                .claim("app_id", appId)
                .claim("host", host)
                .build()
        return SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims).apply { sign(MACSigner(key.toByteArray(Charsets.UTF_8))) }.serialize()
    }

    /** 서명(HS256만)·발급자·대상·용도·유효기간을 확인하고 앱과 호스트를 돌려줍니다. 시계 오차는 허용하지 않습니다. */
    fun verify(
        key: String,
        token: String,
        clock: Clock = Clock.systemUTC(),
    ): ThumbnailCaptureClaims {
        try {
            requireValidKey(key)
            val jwt = SignedJWT.parse(token)
            if (jwt.header.algorithm != JWSAlgorithm.HS256 || !jwt.verify(MACVerifier(key.toByteArray(Charsets.UTF_8)))) throw invalid()
            val claims = jwt.jwtClaimsSet
            val now = clock.instant()
            val issuedAt = claims.issueTime?.toInstant() ?: throw invalid()
            val expiresAt = claims.expirationTime?.toInstant() ?: throw invalid()
            UUID.fromString(claims.jwtid)
            val appId = (claims.getClaim("app_id") as? Number)?.toLong() ?: throw invalid()
            val host = claims.getStringClaim("host") ?: throw invalid()
            val valid =
                claims.issuer == ISSUER &&
                    claims.audience == listOf(AUDIENCE) &&
                    claims.subject == SUBJECT &&
                    claims.getStringClaim("token_use") == TOKEN_USE &&
                    !issuedAt.isAfter(now) &&
                    expiresAt.isAfter(now) &&
                    Duration.between(issuedAt, expiresAt) <= TIME_TO_LIVE &&
                    claims.notBeforeTime?.toInstant()?.isAfter(now) != true &&
                    appId > 0 &&
                    host.isNotBlank()
            if (!valid) throw invalid()
            return ThumbnailCaptureClaims(appId, host)
        } catch (e: InvalidThumbnailCaptureTokenException) {
            throw e
        } catch (_: ParseException) {
            throw invalid()
        } catch (_: JOSEException) {
            throw invalid()
        } catch (_: IllegalArgumentException) {
            throw invalid()
        } catch (_: ClassCastException) {
            throw invalid()
        }
    }

    private fun invalid() = InvalidThumbnailCaptureTokenException()
}
