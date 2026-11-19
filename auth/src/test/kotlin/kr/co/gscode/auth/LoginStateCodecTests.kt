package kr.co.gscode.auth

import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEHeader
import com.nimbusds.jose.crypto.DirectEncrypter
import com.nimbusds.jwt.EncryptedJWT
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import kr.co.gscode.auth.loginstate.LoginStateCodec
import kr.co.gscode.auth.loginstate.LoginStateProperties
import kr.co.gscode.auth.loginstate.LoginStateType
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 로그인 진행 정보 JWE(ADR 0060): 위조·변조·만료·다른 용도·키 교체를 확인합니다. 키는 테스트용 합성 값입니다. */
class LoginStateCodecTests {
    private val now = Instant.parse("2026-11-19T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val keyA = key(1)
    private val keyB = key(2)

    private fun key(seed: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { (it + seed).toByte() })

    private fun codec(
        key: String = keyA,
        previous: String = "",
        at: Clock = clock,
    ) = LoginStateCodec(LoginStateProperties(key, previous), at)

    @Test
    fun `같은 키를 가진 다른 인스턴스는 열고 값은 암호화되어 보이지 않는다`() {
        val token = codec().seal(LoginStateType.OIDC_REQUEST, mapOf("cv" to "synthetic-verifier"), Duration.ofMinutes(10))
        // 서명만 한 JWT와 달리 본문(PKCE 검증값)이 base64로도 드러나지 않습니다.
        val decoded = token.split('.').joinToString("") { String(Base64.getUrlDecoder().decode(it), Charsets.ISO_8859_1) }
        assertFalse(decoded.contains("synthetic-verifier"))
        assertEquals(5, token.split('.').size)
        assertTrue(token.split('.')[1].isEmpty(), "dir 방식이라 암호화된 키 부분이 비어 있습니다")
        val opened = assertNotNull(codec().open(LoginStateType.OIDC_REQUEST, token))
        assertEquals(mapOf("cv" to "synthetic-verifier"), opened.values)
        assertEquals(now.plusSeconds(600), opened.expiresAt)
        val header = EncryptedJWT.parse(token).header
        assertEquals(JWEAlgorithm.DIR, header.algorithm)
        assertEquals(EncryptionMethod.A256GCM, header.encryptionMethod)
        assertEquals("gscode-oidc-request", header.type.type)
    }

    @Test
    fun `다른 키, 변조, 다른 용도, 만료, 서명 없는 값은 모두 열지 않는다`() {
        val token = codec().seal(LoginStateType.OIDC_REQUEST, mapOf("cv" to "v"), Duration.ofMinutes(10))
        assertNull(codec(keyB).open(LoginStateType.OIDC_REQUEST, token))
        val parts = token.split('.').toMutableList()
        parts[3] = parts[3].replaceRange(0, 1, if (parts[3][0] == 'A') "B" else "A")
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, parts.joinToString(".")))
        assertNull(codec().open(LoginStateType.BROWSER_REUSE, token))
        assertNull(codec(at = Clock.fixed(now.plusSeconds(600), ZoneOffset.UTC)).open(LoginStateType.OIDC_REQUEST, token))
        assertNotNull(codec(at = Clock.fixed(now.plusSeconds(599), ZoneOffset.UTC)).open(LoginStateType.OIDC_REQUEST, token))
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, PlainJWT(JWTClaimsSet.Builder().claim("cv", "v").build()).serialize()))
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, "not-a-token"))
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, null))
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, "a".repeat(5000)))
    }

    @Test
    fun `typ를 바꿔 다시 암호화하려면 키가 필요하고, 헤더만 바꾸면 복호화에 실패한다`() {
        val token = codec().seal(LoginStateType.BROWSER_REUSE, mapOf("t" to "x"), Duration.ofMinutes(10))
        val parts = token.split('.').toMutableList()
        val header =
            JWEHeader
                .Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
                .type(JOSEObjectType("gscode-oidc-request"))
                .keyID(EncryptedJWT.parse(token).header.keyID)
                .build()
        parts[0] = header.toBase64URL().toString()
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, parts.joinToString(".")))
        // 만료가 없는 값과 문자열이 아닌 값은 받지 않습니다.
        val raw = Base64.getDecoder().decode(keyA)
        val noExpiry =
            EncryptedJWT(header, JWTClaimsSet.Builder().claim("cv", "v").build()).apply {
                encrypt(DirectEncrypter(SecretKeySpec(raw, "AES")))
            }
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, noExpiry.serialize()))
        val numeric =
            EncryptedJWT(
                header,
                JWTClaimsSet
                    .Builder()
                    .expirationTime(Date.from(now.plusSeconds(60)))
                    .claim("cv", 1)
                    .build(),
            ).apply { encrypt(DirectEncrypter(SecretKeySpec(raw, "AES"))) }
        assertNull(codec().open(LoginStateType.OIDC_REQUEST, numeric.serialize()))
    }

    @Test
    fun `키를 바꾼 뒤 이전 키로 만든 값은 previous-key가 있을 때만 연다`() {
        val old = codec(keyA).seal(LoginStateType.OIDC_REQUEST, mapOf("cv" to "v"), Duration.ofMinutes(10))
        assertNull(codec(keyB).open(LoginStateType.OIDC_REQUEST, old))
        val rotated = codec(keyB, previous = keyA)
        assertNotNull(rotated.open(LoginStateType.OIDC_REQUEST, old))
        // 새로 만드는 값은 현재 키로 암호화해 이전 키만 가진 pod는 열지 못합니다.
        val fresh = rotated.seal(LoginStateType.OIDC_REQUEST, mapOf("cv" to "v"), Duration.ofMinutes(10))
        assertNull(codec(keyA).open(LoginStateType.OIDC_REQUEST, fresh))
        assertNotNull(codec(keyB).open(LoginStateType.OIDC_REQUEST, fresh))
    }

    @Test
    fun `키 형식이 틀리면 기동을 거절하고, 키가 없으면 pod마다 다른 임시 키를 쓴다`() {
        assertFailsWith<IllegalArgumentException> { codec("short") }
        assertFailsWith<IllegalArgumentException> { codec(Base64.getEncoder().encodeToString(ByteArray(16))) }
        assertFailsWith<IllegalArgumentException> { codec("", previous = keyA) }
        assertFailsWith<IllegalArgumentException> { codec(keyA, previous = keyA) }
        // base64url 형식도 받습니다.
        assertFalse(codec(Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getDecoder().decode(keyA))).ephemeral)
        val podA = codec("")
        val podB = codec("")
        assertTrue(podA.ephemeral)
        val token = podA.seal(LoginStateType.OIDC_REQUEST, mapOf("cv" to "v"), Duration.ofMinutes(10))
        assertNotNull(podA.open(LoginStateType.OIDC_REQUEST, token))
        assertNull(podB.open(LoginStateType.OIDC_REQUEST, token))
    }
}
