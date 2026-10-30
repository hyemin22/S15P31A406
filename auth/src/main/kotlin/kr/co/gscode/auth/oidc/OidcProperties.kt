package kr.co.gscode.auth.oidc

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** 로그인할 수 있는 Entra 테넌트입니다. 회원 식별자의 tid로 구분하므로 DB에 따로 저장하지 않습니다. */
enum class IdentityProvider(
    val registrationId: String,
) {
    CORP("entra-corp"),
    DEV("entra-dev"),
    ;

    val startPath: String get() = START_PREFIX + registrationId
    val callbackPath: String get() = CALLBACK_PREFIX + registrationId

    companion object {
        const val START_PREFIX = "/oauth2/authorization/"
        const val CALLBACK_PREFIX = "/login/oauth2/code/"

        fun of(registrationId: String?): IdentityProvider? = entries.find { it.registrationId == registrationId }
    }
}

/** Secret이 자동 생성된 toString에 노출되지 않도록 일반 클래스를 사용합니다. */
class OidcRegistrationProperties(
    val enabled: Boolean = true,
    val issuerUri: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val nameClaim: String = "name",
    val emailClaim: String = "email",
) {
    /** 끄지 않았고 issuer가 있으면 켜집니다. 회사 값을 아직 등록하지 않은 환경은 값이 없어 꺼집니다. */
    val active: Boolean get() = enabled && issuerUri.isNotBlank()

    val tenantId: String get() =
        URI(issuerUri)
            .path
            .substringAfter('/')
            .substringBefore('/')
            .lowercase()

    internal fun validate(name: String) {
        require(listOf(nameClaim, emailClaim).all { CLAIM.matches(it) }) {
            "$name OIDC 사용자 클레임 이름을 지정해야 합니다."
        }
        if (!enabled) return
        require(listOf(issuerUri, clientId, clientSecret).all { it.isBlank() } || active) {
            "$name OIDC 값은 issuer부터 함께 지정해야 합니다."
        }
        if (!active) return
        require(clientId.isNotBlank() && clientSecret.isNotBlank()) { "$name OIDC Client ID/Secret이 필요합니다." }
        val issuer = URI(issuerUri)
        require(
            issuer.scheme == "https" &&
                issuer.host == "login.microsoftonline.com" &&
                issuer.port == -1 &&
                issuer.rawUserInfo == null &&
                issuer.rawQuery == null &&
                issuer.rawFragment == null &&
                Regex("/${OidcProperties.GUID.pattern}/v2\\.0").matches(issuer.path),
        ) {
            "$name: 특정 Entra 테넌트의 HTTPS v2 Issuer를 지정해야 합니다."
        }
    }

    private companion object {
        val CLAIM = Regex("[A-Za-z0-9_.:/-]{1,255}")
    }
}

@ConfigurationProperties("auth.oidc")
class OidcProperties(
    val redirectBaseUrl: String = "",
    val forceLogin: Boolean = true,
    val localCorpCallbackEnabled: Boolean = false,
    val corp: OidcRegistrationProperties = OidcRegistrationProperties(),
    val dev: OidcRegistrationProperties = OidcRegistrationProperties(),
) {
    init {
        corp.validate("회사(entra-corp)")
        dev.validate("개발용(entra-dev)")
        if (enabled) {
            val base = URI(redirectBaseUrl)
            require(
                base.scheme == "https" &&
                    base.host != null &&
                    base.rawUserInfo == null &&
                    base.rawPath.isNullOrEmpty() &&
                    base.rawQuery == null &&
                    base.rawFragment == null,
            ) { "Entra 로그인 콜백의 HTTPS 인증 서버 주소(AUTH_PUBLIC_ORIGIN)가 필요합니다." }
        }
        if (corp.active && dev.active) {
            require(corp.tenantId != dev.tenantId) { "회사와 개발용 OIDC는 서로 다른 테넌트여야 합니다." }
        }
    }

    /** 켜진 등록 정보. 로그인 화면은 이 순서로 버튼을 보여 줍니다. */
    val providers: List<IdentityProvider> get() = IdentityProvider.entries.filter { registration(it).active }

    val enabled: Boolean get() = providers.isNotEmpty()

    fun registration(provider: IdentityProvider): OidcRegistrationProperties =
        when (provider) {
            IdentityProvider.CORP -> corp
            IdentityProvider.DEV -> dev
        }

    /** Entra 앱의 Web Redirect URI에 같은 주소를 등록합니다. */
    fun redirectUri(provider: IdentityProvider): String =
        if (localCorpCallbackEnabled && provider == IdentityProvider.CORP) {
            "http://localhost:3000/auth/callback"
        } else {
            redirectBaseUrl + provider.callbackPath
        }

    /** 회원 식별자(`<tid>:<oid>`)의 테넌트로 켜진 등록 정보를 찾습니다. 옛 형식이나 꺼진 테넌트면 null입니다. */
    fun identityProviderOf(subject: String): IdentityProvider? {
        val tenant = subject.substringBefore(':', "").lowercase()
        return providers.find { registration(it).tenantId == tenant }
    }

    companion object {
        val GUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}
