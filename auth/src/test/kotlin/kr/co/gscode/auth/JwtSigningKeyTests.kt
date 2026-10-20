package kr.co.gscode.auth

import kr.co.gscode.auth.token.config.JwtConfiguration
import kr.co.gscode.auth.token.config.JwtProperties
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.mock.env.MockEnvironment
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class JwtSigningKeyTests {
    @TempDir
    lateinit var directory: Path

    private val configuration = JwtConfiguration()
    private val resources = DefaultResourceLoader()

    @Test
    fun `local은 키 위치가 없으면 실행마다 새 키를 만든다`() {
        val properties = JwtProperties("https://issuer.example.invalid", "test")

        val first = configuration.signingKey(properties, resources, environment("local"))
        val second = configuration.signingKey(properties, resources, environment("local"))

        assertNotEquals(first.modulus, second.modulus)
    }

    @Test
    fun `local도 키 위치를 설정하면 그 키를 읽어 배포·운영 서버와 같은 키를 쓴다`() {
        val pair = keyPair()
        val properties = writeKeys(pair)

        val key = configuration.signingKey(properties, resources, environment("local"))

        assertEquals(pair.public, key.toRSAPublicKey())
        assertEquals(pair.private, key.toRSAPrivateKey())
    }

    @Test
    fun `키 위치를 하나만 설정하거나 로컬 외 환경에서 비우면 시작하지 않는다`() {
        val properties = writeKeys(keyPair())

        assertFailsWith<IllegalArgumentException> {
            configuration.signingKey(properties.copy(privateKeyLocation = ""), resources, environment("local"))
        }
        assertFailsWith<IllegalArgumentException> {
            configuration.signingKey(JwtProperties("https://issuer.example.invalid", "test"), resources, environment("dev"))
        }
    }

    @Test
    fun `공개키와 개인키가 서로 다른 쌍이면 시작하지 않는다`() {
        val properties = writeKeys(keyPair())
        val other = writeKeys(keyPair(), prefix = "other")

        assertFailsWith<IllegalArgumentException> {
            configuration.signingKey(properties.copy(privateKeyLocation = other.privateKeyLocation), resources, environment("local"))
        }
    }

    private fun environment(profile: String) = MockEnvironment().apply { setActiveProfiles(profile) }

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun writeKeys(
        pair: KeyPair,
        prefix: String = "jwt",
    ): JwtProperties {
        val publicKey = directory.resolve("$prefix-public.pem")
        val privateKey = directory.resolve("$prefix-private.pem")
        publicKey.writeText(pem("PUBLIC KEY", pair.public.encoded))
        privateKey.writeText(pem("PRIVATE KEY", pair.private.encoded))
        return JwtProperties(
            "https://issuer.example.invalid",
            "test",
            publicKeyLocation = publicKey.toUri().toString(),
            privateKeyLocation = privateKey.toUri().toString(),
        )
    }

    private fun pem(
        type: String,
        der: ByteArray,
    ): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN $type-----\n$body\n-----END $type-----\n"
    }
}
