package kr.co.gscode.auth.oidc

import org.slf4j.LoggerFactory
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import java.nio.charset.StandardCharsets
import java.util.UUID

data class OidcLoginClaims(
    val subject: String,
    val name: String,
    val email: String,
    val employeeNo: String,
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
            // 사번이 없을 때의 임시 값은 local 프로필의 개발용 테넌트에만 씁니다(회사 계정은 사번이 있어야 합니다).
            val useTemporaryNumber =
                provider == IdentityProvider.DEV &&
                    properties.localEmployeeNumberFallback &&
                    user.idToken.claims[registration.employeeNumberClaim] == null
            val expected =
                linkedMapOf(
                    "tid" to 36,
                    "oid" to 36,
                    registration.nameClaim to 100,
                    registration.emailClaim to 255,
                    registration.employeeNumberClaim to 50,
                )
            val invalid =
                expected
                    .filter { (key, max) ->
                        if (key == registration.employeeNumberClaim && useTemporaryNumber) return@filter false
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
            return OidcLoginClaims(
                registration.tenantId + ":" + oid,
                claim(registration.nameClaim),
                claim(registration.emailClaim),
                if (useTemporaryNumber) {
                    "local-" +
                        UUID.nameUUIDFromBytes(
                            "${registration.issuerUri}\u0000${claim("oid")}".toByteArray(StandardCharsets.UTF_8),
                        )
                } else {
                    claim(registration.employeeNumberClaim)
                },
            )
        }
    }
}
