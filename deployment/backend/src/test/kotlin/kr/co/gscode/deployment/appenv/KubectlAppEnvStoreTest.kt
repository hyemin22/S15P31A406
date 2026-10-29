package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 로컬 E2E 저장소(kubectl) 단위 테스트입니다. kubectl은 Secret 하나를 메모리에 둔 가짜로 바꿉니다. */
@ExtendWith(OutputCaptureExtension::class)
class KubectlAppEnvStoreTest {
    private val jsonMapper = JsonMapper.builder().build()
    private val kubectl = FakeKubectl(jsonMapper)
    private val store = KubectlAppEnvStore("docker-desktop", jsonMapper, kubectl) { OffsetDateTime.parse("2026-10-28T10:00:00+09:00") }

    @Test
    fun `값을 앱 Namespace의 Secret app-env에 쓰고 Namespace도 함께 만든다`() {
        store.put(3, "API_BASE_URL", "https://api.example.com", secret = false)
        store.put(3, "WEATHER_API_KEY", "k-123", secret = true)

        val applied = jsonMapper.readTree(kubectl.applied.last())
        val (namespace, secret) = applied.path("items").values().toList()
        assertEquals("app-3", namespace.path("metadata").path("name").asString())
        assertEquals(
            "true",
            namespace
                .path("metadata")
                .path("labels")
                .path("gscode.co.kr/managed")
                .asString(),
        )
        assertEquals("app-env", secret.path("metadata").path("name").asString())
        assertEquals("k-123", String(Base64.getDecoder().decode(secret.path("data").path("WEATHER_API_KEY").asString())))
        assertTrue(kubectl.calls.all { it.take(2) == listOf("--context", "docker-desktop") })
        // 값은 명령 인자로 넘기지 않습니다.
        assertTrue(kubectl.calls.flatten().none { it.contains("k-123") })
    }

    @Test
    fun `목록은 비밀정보 값을 돌려주지 않고 쓸 때마다 버전이 오른다`() {
        store.put(3, "WEATHER_API_KEY", "k-123", secret = true)
        store.put(3, "API_BASE_URL", "a", secret = false)
        store.put(3, "API_BASE_URL", "b", secret = false)

        val listed = store.list(3)

        assertEquals(listOf("API_BASE_URL", "WEATHER_API_KEY"), listed.map { it.key })
        assertEquals("b", listed[0].value)
        assertEquals("2", listed[0].version)
        assertNull(listed[1].value)
        assertEquals(OffsetDateTime.parse("2026-10-28T10:00:00+09:00"), listed[1].updatedAt)
    }

    @Test
    fun `Secret이 없으면 빈 목록이고 지울 것이 없으면 kubectl apply를 부르지 않는다`() {
        assertTrue(store.list(3).isEmpty())
        store.delete(3, listOf("NOTHING"))
        assertTrue(kubectl.applied.isEmpty())

        store.put(3, "A", "1", secret = false)
        store.put(3, "B", "2", secret = false)
        store.delete(3, listOf("A"))
        assertEquals(listOf("B"), store.list(3).map { it.key })
    }

    @Test
    fun `kubectl이 실패하면 외부 연동 실패로 알리고 값을 로그에 남기지 않는다`(output: CapturedOutput) {
        kubectl.failApply = true

        val error = assertFailsWith<BusinessException> { store.put(3, "WEATHER_API_KEY", "k-secret-123", secret = true) }

        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
        assertTrue(output.all.contains("exitCode=1"))
        assertFalse(output.all.contains("k-secret-123"))
    }

    /** `get secret ... -o json --ignore-not-found`와 `apply -f -`만 흉내 냅니다. */
    private class FakeKubectl(
        private val jsonMapper: JsonMapper,
    ) : KubectlRunner {
        val calls = mutableListOf<List<String>>()
        val applied = mutableListOf<String>()
        var secret: String? = null
        var failApply = false

        override fun run(
            args: List<String>,
            stdin: String?,
        ): KubectlResult {
            calls += args
            return when (args[2]) {
                "get" -> KubectlResult(0, secret.orEmpty(), "")
                "apply" -> {
                    if (failApply) return KubectlResult(1, "", "error: k8s unavailable\nmore detail")
                    applied += checkNotNull(stdin)
                    secret = jsonMapper.writeValueAsString(jsonMapper.readTree(stdin).path("items").get(1))
                    KubectlResult(0, "applied", "")
                }
                else -> error("모르는 명령: $args")
            }
        }
    }
}
