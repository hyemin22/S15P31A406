package kr.co.gscode.auth.saml

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

@ConfigurationProperties("auth.saml")
data class SamlProperties(
    val enabled: Boolean = false,
    val metadataLocation: String = "",
    val entityId: String = "",
    val acsUrl: String = "",
    val subjectAttribute: String = "",
    val nameAttribute: String = "",
    val emailAttribute: String = "",
    val employeeNumberAttribute: String = "",
    /** 로그인할 때마다 IdP가 계정을 다시 확인하게 합니다. 끄면 IdP에 남은 세션으로 바로 로그인합니다. */
    val forceAuthn: Boolean = true,
) {
    init {
        if (enabled) {
            require(
                listOf(
                    metadataLocation,
                    entityId,
                    acsUrl,
                    subjectAttribute,
                    nameAttribute,
                    emailAttribute,
                    employeeNumberAttribute,
                ).all { it.isNotBlank() },
            ) {
                "SAML 메타데이터, SP 식별자, ACS와 사용자 속성 매핑이 필요합니다."
            }
            val acs = URI(acsUrl)
            require(
                acs.scheme == "https" &&
                    acs.host != null &&
                    acs.rawUserInfo == null &&
                    acs.path == "/api/v1/auth/sso/acs" &&
                    acs.rawQuery == null &&
                    acs.rawFragment == null,
            )
            require(
                metadataLocation.startsWith("https://") ||
                    metadataLocation.startsWith("file:") ||
                    metadataLocation.startsWith("classpath:"),
            ) { "신뢰된 HTTPS 또는 파일 메타데이터를 사용합니다." }
        }
    }
}
