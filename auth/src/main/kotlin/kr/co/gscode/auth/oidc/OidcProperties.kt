package kr.co.gscode.auth.oidc

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** Secret이 자동 생성된 toString에 노출되지 않도록 일반 클래스를 사용합니다. */
@ConfigurationProperties("auth.oidc")
class OidcProperties(
    val enabled: Boolean = false,
    val issuerUri: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val redirectUri: String = "",
    val subjectClaim: String = "oid",
    val nameClaim: String = "name",
    val emailClaim: String = "email",
    val employeeNumberClaim: String = "employeeNo",
    val forceLogin: Boolean = true,
    val localEmployeeNumberFallback: Boolean = false,
) {
    init {
        require(subjectClaim == "oid") { "Entra 회원 식별자는 변경 불가능한 oid 클레임만 사용할 수 있습니다." }
        if (enabled) {
            require(listOf(issuerUri, clientId, clientSecret, redirectUri).all { it.isNotBlank() }) {
                "OIDC 발급자, Client ID/Secret과 Redirect URI가 필요합니다."
            }
            val issuer = URI(issuerUri)
            require(
                issuer.scheme == "https" &&
                    issuer.host == "login.microsoftonline.com" &&
                    issuer.port == -1 &&
                    issuer.rawUserInfo == null &&
                    issuer.rawQuery == null &&
                    issuer.rawFragment == null &&
                    Regex("/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/v2\\.0").matches(issuer.path),
            ) {
                "특정 Entra 테넌트의 HTTPS v2 Issuer를 지정해야 합니다."
            }
            val redirect = URI(redirectUri)
            require(
                redirect.scheme == "https" &&
                    redirect.host != null &&
                    redirect.rawUserInfo == null &&
                    redirect.rawQuery == null &&
                    redirect.rawFragment == null &&
                    redirect.path in setOf("/login/oauth2/code/ent", "/api/v1/auth/sso/acs", "/api/v1/auth/sso/callback"),
            ) { "Entra에 등록된 HTTPS 로그인 콜백 주소가 필요합니다." }
        }
        require(listOf(subjectClaim, nameClaim, emailClaim, employeeNumberClaim).all { Regex("[A-Za-z0-9_.:/-]{1,255}").matches(it) }) {
            "OIDC 사용자 클레임 이름을 지정해야 합니다."
        }
    }

    val callbackPath: String get() = URI(redirectUri).path

    val tenantId: String get() = URI(issuerUri).path.substringAfter('/').substringBefore('/')

    companion object {
        const val REGISTRATION_ID = "ent"
        const val START_PATH = "/oauth2/authorization/ent"
    }
}
