package kr.co.gscode.common.auth

import org.springframework.security.oauth2.jwt.Jwt
import java.time.Instant
import java.util.UUID

/**
 * 검증된 플랫폼 액세스 토큰에 담긴 사용자 정보입니다.
 * 배포·운영 모듈은 DB를 조회하지 않고도 이 값으로 요청한 회원과 역할을 알 수 있습니다.
 */
data class PlatformPrincipal(
    val memberId: Long,
    val roles: Set<PlatformRole>,
    val sessionId: UUID,
    val tokenId: UUID,
    val expiresAt: Instant,
) {
    fun hasRole(role: PlatformRole): Boolean = role in roles

    companion object {
        /** 토큰 클레임을 읽습니다. 형식이 틀리면 null입니다. [PlatformAccessTokenValidator]를 통과한 토큰은 항상 읽힙니다. */
        fun fromOrNull(jwt: Jwt): PlatformPrincipal? {
            val memberId = jwt.subject?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val roleNames = jwt.getClaimAsStringList(PlatformClaims.ROLES).orEmpty()
            val roles = roleNames.mapNotNull { name -> PlatformRole.entries.firstOrNull { it.name == name } }.toSet()
            if (roles.isEmpty() || roles.size != roleNames.toSet().size) return null
            val sessionId = jwt.getClaimAsString(PlatformClaims.SESSION_ID)?.toUuidOrNull() ?: return null
            val tokenId = jwt.id?.toUuidOrNull() ?: return null
            val expiresAt = jwt.expiresAt ?: return null
            return PlatformPrincipal(memberId, roles, sessionId, tokenId, expiresAt)
        }

        fun from(jwt: Jwt): PlatformPrincipal = requireNotNull(fromOrNull(jwt)) { "플랫폼 액세스 토큰의 클레임이 올바르지 않습니다." }

        private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
    }
}
