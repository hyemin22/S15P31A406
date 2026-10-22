package kr.co.gscode.auth.token.service

import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Service
class AccessTokenBlocklist(
    private val redis: StringRedisTemplate,
    private val clock: Clock,
) {
    // 검증된 액세스 토큰만 내부 관리 코드에서 전달합니다. 공개 등록 API는 제공하지 않습니다.
    fun block(jwt: Jwt) {
        require(jwt.getClaimAsString(PlatformClaims.TOKEN_USE) == PlatformClaims.TOKEN_USE_ACCESS)
        val id = UUID.fromString(jwt.id)
        val ttl = Duration.between(clock.instant(), requireNotNull(jwt.expiresAt))
        if (!ttl.isNegative && !ttl.isZero) redis.opsForValue().set("auth:blacklist:$id", "1", ttl)
    }

    fun contains(id: UUID): Boolean = redis.hasKey("auth:blacklist:$id")
}
