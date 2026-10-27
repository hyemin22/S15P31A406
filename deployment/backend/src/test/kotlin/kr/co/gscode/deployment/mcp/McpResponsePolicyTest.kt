package kr.co.gscode.deployment.mcp

import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpResponsePolicyTest {
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val policy = McpResponsePolicy(mapper)

    @Test
    fun `한글과 중복 본문을 포함한 전체 응답 크기를 제한하고 잘랐음을 표시한다`() {
        val source =
            mapper.valueToTree<tools.jackson.databind.JsonNode>(
                mapOf(
                    "data" to
                        List(50) {
                            mapOf(
                                "projectId" to it,
                                "appTypes" to listOf("frontend", "fullstack"),
                                "description" to "한글 설명 ".repeat(1000),
                            )
                        },
                ),
            )
        val result = policy.success(source)
        val wire =
            mapper.writeValueAsBytes(
                mapOf(
                    "content" to listOf(mapOf("type" to "text", "text" to result.text)),
                    "structuredContent" to result.structured,
                    "isError" to result.isError,
                ),
            )
        assertFalse(result.isError)
        assertTrue(wire.size <= McpResponsePolicy.MAX_WIRE_BYTES)
        assertTrue(checkNotNull(result.structured).path("truncated").asBoolean())
        assertEquals(50, source.path("data").size())
        assertEquals(
            2,
            checkNotNull(result.structured)
                .path("data")
                .values()
                .first()
                .path("appTypes")
                .size(),
        )
    }

    @Test
    fun `빌드 로그는 줄일 때 실패 원인이 있는 뒷부분을 남긴다`() {
        val log = (1..2_000).joinToString("\n") { "step $it" } + "\nERROR: build failed"
        val result = policy.success(mapper.valueToTree(mapOf("deploymentId" to "3-abc", "log" to log, "truncated" to true)))

        val kept = checkNotNull(result.structured).path("log").asString()
        assertTrue(kept.startsWith("…"))
        assertTrue(kept.endsWith("ERROR: build failed"))
        assertFalse(kept.contains("step 1\n"))
    }

    @Test
    fun `오류는 다음 행동과 재시도 여부와 포털 주소를 보존한다`() {
        val result = policy.error("ERR-COMMON-07", "응답 불명", "먼저 기존 요청을 조회하세요.", false, "https://portal.example/apps/1")
        val error = checkNotNull(result.structured).path("error")
        assertTrue(result.isError)
        assertFalse(error.path("retryable").asBoolean())
        assertEquals("https://portal.example/apps/1", error.path("portalUrl").asString())
        assertTrue(error.path("hint").asString().contains("기존 요청"))
    }

    @Test
    fun `도구 호출 한도는 연결별로 나누고 남은 대기 시간을 돌려준다`() {
        val limiter =
            McpRateLimiter(McpResourceProperties(requestsPerMinute = 2), Clock.fixed(Instant.ofEpochMilli(10_000), ZoneOffset.UTC))
        assertEquals(null, limiter.retryAfter("one"))
        assertEquals(null, limiter.retryAfter("one"))
        assertEquals(50, limiter.retryAfter("one"))
        assertEquals(null, limiter.retryAfter("two"))
    }
}
