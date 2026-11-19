package kr.co.gscode.auth.loginstate

import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEHeader
import com.nimbusds.jose.crypto.DirectDecrypter
import com.nimbusds.jose.crypto.DirectEncrypter
import com.nimbusds.jwt.EncryptedJWT
import com.nimbusds.jwt.JWTClaimsSet
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 로그인 진행 정보 암호화 키(S15P31A406-599). 32바이트 값을 base64로 넣습니다. 플랫폼 JWT 서명 키와 다른 전용 키입니다.
 * [previousKey]는 키를 바꾼 뒤 10분 동안만 둡니다. 둘 다 비우면 pod마다 기동할 때 임시 키를 만들어, pod 1개에서만 로그인이 이어집니다.
 */
@ConfigurationProperties("auth.login-state")
data class LoginStateProperties(
    val key: String = "",
    val previousKey: String = "",
)

/** 같은 키로 만든 값이라도 용도가 다르면 열지 않도록 JWE 헤더의 typ로 구분합니다. */
enum class LoginStateType(
    val typ: String,
) {
    OIDC_REQUEST("gscode-oidc-request"),
    BROWSER_REUSE("gscode-oidc-browser"),

    /** 앱 로그인 흐름: 인증 주소로 넘기는 state(흐름 ID·앱 호스트)와 앱 주소의 흐름 쿠키(흐름 ID·앱 호스트·돌아갈 경로). */
    APP_FLOW_STATE("gscode-app-state"),
    APP_FLOW_COOKIE("gscode-app-flow"),
}

data class OpenedLoginState(
    val values: Map<String, String>,
    val expiresAt: Instant,
)

/**
 * 로그인 전 상태를 서버에 두지 않고 브라우저 쿠키에 담기 위한 dir + A256GCM JWE입니다(ADR 0060).
 * 키 없이는 읽거나 고칠 수 없고, 만료·용도(typ)·키 ID(kid)가 맞지 않으면 열지 않습니다.
 */
@Component
@EnableConfigurationProperties(LoginStateProperties::class)
class LoginStateCodec(
    properties: LoginStateProperties,
    private val clock: Clock,
) {
    private class Key(
        val id: String,
        val secret: SecretKey,
    )

    private val current: Key
    private val accepted: Map<String, Key>

    /** 설정한 키가 없어 이 pod에서만 통하는 임시 키를 쓰는지 여부입니다. */
    val ephemeral: Boolean = properties.key.isBlank()

    init {
        require(!(ephemeral && properties.previousKey.isNotBlank())) { "auth.login-state.previous-key만 넣을 수 없습니다." }
        if (ephemeral) {
            log.warn("auth.login-state.key가 없어 임시 키를 씁니다. 인증 서버 pod가 여러 개면 로그인이 실패합니다.")
        }
        current = key(if (ephemeral) ByteArray(KEY_BYTES).also(random::nextBytes) else decode(properties.key, "key"))
        val previous = properties.previousKey.takeIf { it.isNotBlank() }?.let { key(decode(it, "previous-key")) }
        require(previous == null || previous.id != current.id) { "auth.login-state.previous-key가 현재 키와 같습니다." }
        accepted = listOfNotNull(current, previous).associateBy { it.id }
    }

    fun seal(
        type: LoginStateType,
        values: Map<String, String>,
        ttl: Duration,
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .expirationTime(Date.from(clock.instant().plus(ttl)))
                .apply { values.forEach { (name, value) -> claim(name, value) } }
                .build()
        val header =
            JWEHeader
                .Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
                .type(JOSEObjectType(type.typ))
                .keyID(current.id)
                .build()
        return EncryptedJWT(header, claims).apply { encrypt(DirectEncrypter(current.secret)) }.serialize()
    }

    /** 위조·변조·만료·다른 용도·모르는 키는 모두 null입니다. 실패 이유는 응답에 드러내지 않습니다. */
    fun open(
        type: LoginStateType,
        token: String?,
    ): OpenedLoginState? {
        if (token == null || token.length > MAX_TOKEN_LENGTH) return null
        val jwt =
            try {
                EncryptedJWT.parse(token)
            } catch (_: ParseException) {
                return null
            }
        val header = jwt.header
        if (header.algorithm != JWEAlgorithm.DIR ||
            header.encryptionMethod != EncryptionMethod.A256GCM ||
            header.compressionAlgorithm != null ||
            header.type?.type != type.typ
        ) {
            return null
        }
        val key = accepted[header.keyID] ?: return null
        val claims =
            try {
                jwt.decrypt(DirectDecrypter(key.secret))
                jwt.jwtClaimsSet
            } catch (_: JOSEException) {
                return null
            } catch (_: ParseException) {
                return null
            } catch (_: IllegalStateException) {
                return null
            }
        val expiresAt = claims.expirationTime?.toInstant() ?: return null
        if (!expiresAt.isAfter(clock.instant())) return null
        val values =
            claims.claims
                .filterKeys { it != "exp" }
                .mapValues { (_, value) -> value as? String ?: return null }
        return OpenedLoginState(values, expiresAt)
    }

    private fun key(bytes: ByteArray): Key {
        // kid는 키의 SHA-256 앞 8바이트입니다. 키를 드러내지 않고 현재 키와 이전 키를 고르는 데만 씁니다.
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(bytes).copyOf(8))
        return Key(id, SecretKeySpec(bytes, "AES"))
    }

    private fun decode(
        value: String,
        name: String,
    ): ByteArray {
        val trimmed = value.trim()
        val bytes =
            runCatching { Base64.getDecoder().decode(trimmed) }
                .recoverCatching { Base64.getUrlDecoder().decode(trimmed) }
                .getOrElse { throw IllegalArgumentException("auth.login-state.${name}는 base64여야 합니다.") }
        require(bytes.size == KEY_BYTES) { "auth.login-state.${name}는 32바이트(base64 44자)여야 합니다." }
        return bytes
    }

    companion object {
        private val log = LoggerFactory.getLogger(LoginStateCodec::class.java)
        private val random = SecureRandom()
        private const val KEY_BYTES = 32
        private const val MAX_TOKEN_LENGTH = 2048

        /** 32바이트 난수를 base64url(패딩 없음, 43자)로 만듭니다. 쿠키 이름에 그대로 쓸 수 있습니다. */
        fun randomToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

        fun sha256(value: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(value)

        /** PKCE S256 code_challenge, OIDC nonce 해시와 같은 계산(base64url(SHA-256))입니다. */
        fun s256(value: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(value.toByteArray(Charsets.US_ASCII)))
    }
}
