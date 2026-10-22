package kr.co.gscode.common.auth

/**
 * 플랫폼 JWT의 클레임 이름입니다. 표준 클레임(`sub`, `iss`, `aud`, `jti`, `iat`, `exp`) 외에 플랫폼이 정한 것만 둡니다.
 * - `sub`: 회원 ID(`member.member_id`)
 * - `sid`: 로그인 세션 ID(UUID)
 * - `token_use`: 액세스 토큰은 `access`, 리프레시 토큰은 `refresh`
 * - `roles`: [PlatformRole] 이름 목록
 */
object PlatformClaims {
    const val SESSION_ID = "sid"
    const val TOKEN_USE = "token_use"
    const val ROLES = "roles"

    const val TOKEN_USE_ACCESS = "access"
    const val TOKEN_USE_REFRESH = "refresh"
}
