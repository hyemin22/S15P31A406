package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 액세스 토큰 대신 EXE 한 릴리스만 120초 동안 읽는 capability다. 같은 공유 키면 다른 pod에서도 검증한다. */
@Component
class LauncherDownloadTickets(
    @Value("\${gscode.launcher.download-ticket-key:}") signingKey: String,
    private val clock: Clock = Clock.systemUTC(),
    @Value("\${gscode.thumbnails.capture.key:}") sharedKey: String = "",
) {
    private val signingKey = signingKey.ifBlank { sharedKey }
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(installer: InstallerDownload): InstallerDownloadTicket {
        val issuedAt = clock.instant().epochSecond
        val expiresAt = issuedAt + VALID_SECONDS
        val nonce = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
        val payload =
            encoder.encodeToString(
                listOf(
                    "v1",
                    installer.version,
                    installer.sourceSha256,
                    installer.sha256,
                    issuedAt,
                    expiresAt,
                    nonce,
                ).joinToString("\n").toByteArray(Charsets.UTF_8),
            )
        val token = "$payload.${encoder.encodeToString(mac(payload))}"
        return InstallerDownloadTicket(PATH, token, installer.filename, installer.sha256, Instant.ofEpochSecond(expiresAt))
    }

    fun verify(token: String): InstallerDownloadGrant {
        // 잘못된 요청에서도 키 미설정은 공개 접근으로 대체하지 않는다.
        requireKey()
        return runCatching {
            check(token.length <= 2048 && token.matches(Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}")))
            val parts = token.split('.')
            check(MessageDigest.isEqual(mac(parts[0]), decoder.decode(parts[1])))
            val fields = decoder.decode(parts[0]).toString(Charsets.UTF_8).split('\n')
            check(fields.size == 7 && fields[0] == "v1")
            check(fields[1].matches(Regex("\\d+\\.\\d+\\.\\d+")))
            check(fields[2].matches(Regex("[a-f0-9]{64}")) && fields[3].matches(Regex("[a-f0-9]{64}")))
            check(fields[6].matches(Regex("[A-Za-z0-9_-]{43}")))
            val issuedAt = fields[4].toLong()
            val expiresAt = fields[5].toLong()
            val now = clock.instant().epochSecond
            check(issuedAt > 0 && expiresAt == issuedAt + VALID_SECONDS && issuedAt <= now + 5 && now < expiresAt)
            InstallerDownloadGrant(fields[1], fields[2], fields[3])
        }.getOrElse { throw BusinessException(ErrorCode.PLUGIN_DOWNLOAD_TICKET_INVALID) }
    }

    private fun requireKey() {
        if (signingKey.toByteArray(Charsets.UTF_8).size < 32) throw BusinessException(ErrorCode.PLUGIN_BUNDLE_UNAVAILABLE)
    }

    private fun mac(payload: String): ByteArray {
        requireKey()

        // 기존 공유 키를 사용하는 경우에도 다른 용도의 서명과 키·메시지 영역을 분리한다.
        fun hmac(
            key: ByteArray,
            value: String,
        ): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(value.toByteArray(Charsets.UTF_8))
            }
        val key = hmac(signingKey.toByteArray(Charsets.UTF_8), "gscode-launcher-download-key-v1")
        return hmac(key, "gscode-launcher-download-ticket-v1\n$payload")
    }

    companion object {
        const val PATH = "/api/v1/plugins/gscode/installer"
        const val VALID_SECONDS = 120L
    }
}

data class InstallerDownloadTicket(
    val downloadUrl: String,
    val ticket: String,
    val filename: String,
    val sha256: String,
    val expiresAt: Instant,
) {
    override fun toString(): String = "InstallerDownloadTicket(filename=$filename, expiresAt=$expiresAt)"
}

data class InstallerDownloadGrant(
    val version: String,
    val sourceSha256: String,
    val sha256: String,
) {
    fun matches(installer: InstallerDownload): Boolean =
        version == installer.version && sourceSha256 == installer.sourceSha256 && sha256 == installer.sha256
}
