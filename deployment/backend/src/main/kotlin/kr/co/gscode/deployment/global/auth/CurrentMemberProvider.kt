package kr.co.gscode.deployment.global.auth

import kr.co.gscode.common.auth.PlatformPrincipal
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.context.annotation.Profile
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/** 요청을 보낸 회원의 ID를 알려 줍니다. */
fun interface CurrentMemberProvider {
    /** 로그인한 회원이 없으면 ERR-COMMON-02(401)를 던집니다. */
    fun currentMemberId(): Long
}

/** 인증 서버가 발급한 플랫폼 JWT의 `sub`(회원 ID)를 씁니다. 토큰 검증은 [JwtSecurityConfiguration]이 마친 상태입니다. */
@Component
@Profile("!local")
class JwtCurrentMemberProvider : CurrentMemberProvider {
    override fun currentMemberId(): Long = currentPrincipal().memberId

    /** 토큰에 담긴 회원 ID·역할·세션 ID입니다. */
    fun currentPrincipal(): PlatformPrincipal {
        val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
        return authentication?.let { PlatformPrincipal.fromOrNull(it.token) } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
    }
}

/**
 * local 프로필 전용 임시 구현입니다. `X-Member-Id` 헤더의 값을 회원 ID로 믿습니다.
 * 누구나 다른 회원으로 행세할 수 있으므로 운영 환경에서 local 프로필을 켜지 않습니다.
 */
@Component
@Profile("local")
class HeaderCurrentMemberProvider : CurrentMemberProvider {
    override fun currentMemberId(): Long {
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
        return request
            ?.getHeader(MEMBER_ID_HEADER)
            ?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
    }

    companion object {
        const val MEMBER_ID_HEADER = "X-Member-Id"
    }
}
