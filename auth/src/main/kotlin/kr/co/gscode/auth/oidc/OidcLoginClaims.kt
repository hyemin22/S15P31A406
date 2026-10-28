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

        fun read(
            user: OidcUser,
            properties: OidcProperties,
        ): OidcLoginClaims {
            val useTemporaryNumber =
                properties.localEmployeeNumberFallback &&
                    user.idToken.claims[properties.employeeNumberClaim] == null
            val expected =
                linkedMapOf(
                    "tid" to 36,
                    properties.subjectClaim to 255,
                    properties.nameClaim to 100,
                    properties.emailClaim to 255,
                    properties.employeeNumberClaim to 50,
                )
            val invalid =
                expected
                    .filter { (key, max) ->
                        if (key == properties.employeeNumberClaim && useTemporaryNumber) return@filter false
                        val value = user.idToken.claims[key]
                        value !is String || value.isBlank() || value.length > max
                    }.keys
            if (invalid.isNotEmpty()) {
                // 허용한 설정의 필드 이름만 기록합니다. 토큰과 실제 사용자 값은 기록하지 않습니다.
                logger.warn("OIDC 필수 클레임 누락 또는 형식 오류: {}", invalid.joinToString(","))
                throw OAuth2AuthenticationException(OAuth2Error("invalid_user_info"), "필수 사용자 정보가 없습니다.")
            }

            fun claim(key: String) = user.idToken.claims.getValue(key) as String
            if (!claim("tid").equals(properties.tenantId, ignoreCase = true)) {
                throw OAuth2AuthenticationException(OAuth2Error("invalid_id_token"), "허용된 테넌트가 아닙니다.")
            }
            return OidcLoginClaims(
                claim(properties.subjectClaim),
                claim(properties.nameClaim),
                claim(properties.emailClaim),
                if (useTemporaryNumber) {
                    "local-" +
                        UUID.nameUUIDFromBytes(
                            "${properties.issuerUri}\u0000${claim(properties.subjectClaim)}".toByteArray(StandardCharsets.UTF_8),
                        )
                } else {
                    claim(properties.employeeNumberClaim)
                },
            )
        }
    }
}
