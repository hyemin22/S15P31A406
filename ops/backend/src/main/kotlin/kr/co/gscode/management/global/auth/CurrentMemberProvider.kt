package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.PlatformPrincipal
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import org.springframework.beans.factory.annotation.Value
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
 * 누구나 다른 회원으로 행세할 수 있으므로 `OPS_LOCAL_AUTH=true`로 명시했을 때만 씁니다. 배포 플랫폼의 local 프로필과 같은 헤더입니다.
 * 공개키도 없고 명시도 없으면(배포 환경에서 공개키 설정이 빠진 경우) 기동하지 않습니다. `bootRun`은 로컬 개발용이라 기본으로 켭니다.
 */
@Component
@ConditionalOnExpression("'\${gscode.auth.jwt.public-key-location:}' == ''")
class HeaderCurrentMemberProvider(
    @param:Value("\${gscode.auth.local-header-auth:false}") localHeaderAuth: Boolean,
) : CurrentMemberProvider {
    init {
        check(localHeaderAuth) {
            "플랫폼 JWT 공개키(AUTH_JWT_PUBLIC_KEY_LOCATION)가 없습니다. 배포 환경이면 공개키를 설정하고, " +
                "로컬 개발이면 OPS_LOCAL_AUTH=true로 로컬 모드(X-Member-Id 헤더)를 명시하세요."
        }
    }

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
