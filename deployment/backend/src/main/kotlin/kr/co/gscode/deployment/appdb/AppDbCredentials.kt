package kr.co.gscode.deployment.appdb

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.rds.RdsUtilities
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 배포 플랫폼이 앱 DB에 접속할 때 쓰는 자격 증명입니다(ADR 0035 9절).
 * 운영은 [IamAppDbCredentials](RDS IAM 토큰), 로컬 E2E는 [PasswordAppDbCredentials](역할 이름의 HMAC)입니다.
 * 값은 로그·예외 메시지에 넣지 않습니다.
 */
interface AppDbCredentials {
    val auth: AppDbAuth

    /** libpq·JDBC의 `sslmode`입니다. IAM 인증은 SSL이 필요하므로 `require`입니다. */
    val sslMode: String

    /** [user]로 로그인할 비밀번호입니다. IAM이면 15분짜리 토큰이라 접속할 때마다 새로 만듭니다. */
    fun password(user: String): String
}

/** RDS IAM 인증 토큰을 만듭니다. 테스트는 가짜로 바꿉니다. */
fun interface RdsTokenSigner {
    fun sign(
        host: String,
        port: Int,
        user: String,
    ): String
}

/**
 * 운영: RDS IAM 토큰으로 로그인합니다. 배포 플랫폼 역할의 `rds-db:connect`(`app-*`, `gscode_app_provisioner`)를 씁니다.
 * 토큰은 서명한 URL이라 AWS를 부르지 않고 만들어집니다.
 */
class IamAppDbCredentials(
    private val host: String,
    private val port: Int,
    private val signer: RdsTokenSigner,
) : AppDbCredentials {
    override val auth: AppDbAuth = AppDbAuth.IAM
    override val sslMode: String = "require"

    override fun password(user: String): String = signer.sign(host, port, user)

    companion object {
        /** Pod Identity(기본 자격 증명 체인)로 서명합니다. */
        fun rdsSigner(
            region: String,
            credentials: AwsCredentialsProvider = DefaultCredentialsProvider.builder().build(),
        ): RdsTokenSigner {
            val utilities =
                RdsUtilities
                    .builder()
                    .region(Region.of(region))
                    .credentialsProvider(credentials)
                    .build()
            return RdsTokenSigner { host, port, user ->
                utilities.generateAuthenticationToken { it.hostname(host).port(port).username(user) }
            }
        }
    }
}

/**
 * 로컬 E2E: 앱 역할의 비밀번호는 로컬 전용 키로 만든 역할 이름의 HMAC-SHA256(16진수)입니다. 저장할 곳이 없고 다시 계산합니다.
 * DB 제공 계정은 로컬 compose가 만든 비밀번호([provisionerPassword])를 씁니다.
 */
class PasswordAppDbCredentials(
    private val key: String,
    private val provisionerUser: String,
    private val provisionerPassword: String,
) : AppDbCredentials {
    init {
        require(key.length >= MIN_KEY_LENGTH) { "APP_DB_LOCAL_PASSWORD_KEY는 ${MIN_KEY_LENGTH}자 이상이어야 합니다." }
        require(provisionerPassword.isNotEmpty()) { "로컬 DB 제공 계정 비밀번호(APP_DB_PROVISIONER_PASSWORD)가 필요합니다." }
    }

    override val auth: AppDbAuth = AppDbAuth.PASSWORD
    override val sslMode: String = "disable"

    override fun password(user: String): String = if (user == provisionerUser) provisionerPassword else rolePassword(user)

    /** 앱 역할의 비밀번호입니다. 16진수라 SQL 문자열에 그대로 넣어도 됩니다. */
    fun rolePassword(role: String): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), ALGORITHM))
        return mac.doFinal(role.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    override fun toString(): String = "PasswordAppDbCredentials(provisionerUser=$provisionerUser)"

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val MIN_KEY_LENGTH = 16
    }
}
