package kr.co.gscode.deployment.global.auth

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * 요청을 보낸 회원의 ID를 알려 줍니다.
 * 인증 서버가 플랫폼 JWT를 발급하기 전까지는 임시 구현을 씁니다. JWT 인증이 생기면 구현만 바꿉니다.
 */
fun interface CurrentMemberProvider {
    /** 로그인한 회원이 없으면 ERR-COMMON-02(401)를 던집니다. */
    fun currentMemberId(): Long
}

/**
 * local·test 프로필 전용 임시 구현입니다. `X-Member-Id` 헤더의 값을 회원 ID로 믿습니다.
 * 누구나 다른 회원으로 행세할 수 있으므로 운영 환경에서 이 프로필을 켜지 않습니다.
 */
@Component
@Profile("local | test")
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

/** local·test가 아닌 환경에서는 인증 수단이 아직 없으므로 모든 요청을 비로그인으로 처리합니다. */
@Component
@Profile("!local & !test")
class UnauthenticatedCurrentMemberProvider : CurrentMemberProvider {
    override fun currentMemberId(): Long = throw BusinessException(ErrorCode.UNAUTHORIZED)
}
