package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.PlatformPrincipal
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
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

/** 플랫폼 JWT 공개키를 설정한 환경입니다. 검증된 토큰의 `sub`(회원 ID)를 씁니다. */
@Component
@ConditionalOnExpression("'\${gscode.auth.jwt.public-key-location:}' != ''")
class JwtCurrentMemberProvider : CurrentMemberProvider {
    override fun currentMemberId(): Long {
        val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
        return authentication?.let { PlatformPrincipal.fromOrNull(it.token)?.memberId } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
    }
}

/**
 * 플랫폼 JWT 공개키를 설정하지 않은 로컬 환경의 임시 구현입니다. `X-Member-Id` 헤더 값을 회원 ID로 믿습니다.
 * 누구나 다른 회원으로 행세할 수 있으므로, 배포 환경에서는 공개키를 반드시 설정합니다. 배포 플랫폼의 local 프로필과 같은 헤더입니다.
 */
@Component
@ConditionalOnExpression("'\${gscode.auth.jwt.public-key-location:}' == ''")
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
