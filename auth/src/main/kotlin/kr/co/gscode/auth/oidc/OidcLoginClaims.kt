package kr.co.gscode.auth.oidc

import org.slf4j.LoggerFactory
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.user.OidcUser

data class OidcLoginClaims(
    val subject: String,
    val name: String,
    val email: String,
    val employeeNo: String,
    val department: String,
) {
    companion object {
        private val logger = LoggerFactory.getLogger(OidcLoginClaims::class.java)

        /**
         * 회원 식별자는 `<tid>:<oid>`입니다. 테넌트마다 oid가 따로 매겨지므로 같은 사람의 회사·개발용 계정은 다른 회원입니다.
         * 이름·이메일로 기존 회원과 합치지 않습니다.
         */
        fun read(
            user: OidcUser,
            properties: OidcProperties,
            provider: IdentityProvider,
        ): OidcLoginClaims {
            val registration = properties.registration(provider)
            val expected =
                linkedMapOf(
                    "tid" to 36,
                    "oid" to 36,
                    registration.nameClaim to 253,
                    registration.emailClaim to 255,
                )
            val invalid =
                expected
                    .filter { (key, max) ->
                        val value = user.idToken.claims[key]
                        value !is String || value.isBlank() || value.length > max
                    }.keys
            if (invalid.isNotEmpty()) {
                // 허용한 설정의 필드 이름만 기록합니다. 토큰과 실제 사용자 값은 기록하지 않습니다.
                logger.warn("OIDC 필수 클레임 누락 또는 형식 오류: {}", invalid.joinToString(","))
                throw OAuth2AuthenticationException(OAuth2Error("invalid_user_info"), "필수 사용자 정보가 없습니다.")
            }

            fun claim(key: String) = user.idToken.claims.getValue(key) as String
            if (!claim("tid").equals(registration.tenantId, ignoreCase = true)) {
                throw OAuth2AuthenticationException(OAuth2Error("invalid_id_token"), "허용된 테넌트가 아닙니다.")
            }
            if (!OidcProperties.GUID.matches(claim("oid"))) {
                logger.warn("OIDC 필수 클레임 누락 또는 형식 오류: oid")
                throw OAuth2AuthenticationException(OAuth2Error("invalid_user_info"), "필수 사용자 정보가 없습니다.")
            }
            val oid = claim("oid").lowercase()
            val profile = DISPLAY_NAME.matchEntire(claim(registration.nameClaim))
            val name =
                profile
                    ?.groupValues
                    ?.get(1)
                    ?.trim()
                    .orEmpty()
            val employeeNo =
                profile
                    ?.groupValues
                    ?.get(2)
                    ?.trim()
                    .orEmpty()
            val department =
                profile
                    ?.groupValues
                    ?.get(3)
                    ?.trim()
                    .orEmpty()
            if (name.length !in 1..100 ||
                !EMPLOYEE_NUMBER.matches(employeeNo) ||
                department.length !in 1..100 ||
                department.any { it.isISOControl() }
            ) {
                logger.warn("OIDC 표시 이름 형식 오류: {}", registration.nameClaim)
                throw OAuth2AuthenticationException(OAuth2Error("invalid_user_info"), "표시 이름은 이름(사번)/부서 형식이어야 합니다.")
            }
            return OidcLoginClaims(
                registration.tenantId + ":" + oid,
                name,
                claim(registration.emailClaim),
                employeeNo,
                department,
            )
        }

        private val DISPLAY_NAME = Regex("([^()/\\p{Cntrl}]+)\\(([^()/\\p{Cntrl}]+)\\)/([^\\r\\n]+)")
        private val EMPLOYEE_NUMBER = Regex("[A-Za-z0-9_-]{1,50}")
    }
}
