package kr.co.gscode.auth.security

import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component

/** 검증된 Authentication만 받습니다. 프로젝트 소유권은 해당 업무 서비스가 별도로 검사합니다. */
@Component("platformAuthorization")
class PlatformAuthorization {
    fun isAdmin(authentication: Authentication?): Boolean = hasRole(authentication, "ADMIN")

    fun canReview(authentication: Authentication?): Boolean = hasRole(authentication, "REVIEWER") || isAdmin(authentication)

    fun canUsePlatform(authentication: Authentication?): Boolean = hasRole(authentication, "DEVELOPER") || canReview(authentication)

    private fun hasRole(
        authentication: Authentication?,
        role: String,
    ): Boolean = authentication?.isAuthenticated == true && authentication.authorities.any { it.authority == "ROLE_$role" }
}
