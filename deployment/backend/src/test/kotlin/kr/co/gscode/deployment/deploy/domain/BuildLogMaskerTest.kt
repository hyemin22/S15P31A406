package kr.co.gscode.deployment.deploy.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 빌드 로그(DEP-10)의 비밀값 가리기 테스트입니다. 값은 형식만 맞춘 가짜입니다. */
class BuildLogMaskerTest {
    @Test
    fun `흔한 토큰 형식은 값 전체를 가린다`() {
        val log =
            listOf(
                "clone with glpat-AbCdEfGhIjKlMnOpQrSt12",
                "aws AKIAABCDEFGHIJKLMNOP done",
                "gh ghp_${"a".repeat(36)}",
                "jwt eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0NSJ9.c2lnbmF0dXJlMTIz",
                "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA\n-----END RSA PRIVATE KEY-----",
            ).joinToString("\n")

        val masked = BuildLogMasker.mask(log)

        listOf("glpat-", "AKIA", "ghp_", "eyJ", "MIIEpAIBAAKCAQEA").forEach { assertFalse(masked.contains(it), it) }
        assertEquals(5, Regex("\\*{4}").findAll(masked).count())
    }

    @Test
    fun `이름과 함께 쓴 비밀값은 이름을 남기고 값만 가린다`() {
        val log =
            """
            DB_PASSWORD=hunter22
            "api_key": "abcd1234"
            Authorization: Bearer abc.def.ghi
            fetch https://deploy:s3cr3t@gitlab.example.com/group/app.git
            JENKINS_API_TOKEN=****
            """.trimIndent()

        assertEquals(
            """
            DB_PASSWORD=****
            "api_key": "****"
            Authorization: Bearer ****
            fetch https://deploy:****@gitlab.example.com/group/app.git
            JENKINS_API_TOKEN=****
            """.trimIndent(),
            BuildLogMasker.mask(log),
        )
    }

    @Test
    fun `비밀값이 없는 로그는 그대로 둔다`() {
        val log = "> npm run build\nvite v7 building for production...\n✓ 42 modules transformed.\nERROR: Test failed (token count 3)"

        assertEquals(log, BuildLogMasker.mask(log))
    }
}
