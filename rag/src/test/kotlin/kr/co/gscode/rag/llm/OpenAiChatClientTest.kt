package kr.co.gscode.rag.llm

import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenAiChatClientTest {
    private val json = JsonMapper.builder().build()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val baseUrl = "http://127.0.0.1:${server.address.port}/v1"
    private var receivedPath: String? = null
    private var receivedAuthorization: String? = null
    private var receivedBody: String = ""

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `chat completions 형식으로 모델과 메시지를 보내고 첫 선택지의 내용을 돌려준다`() {
        respond(200, """{"choices":[{"message":{"role":"assistant","content":"{\"features\":[]}"}}]}""")

        val content = OpenAiChatClient(OpenAiChatSettings("$baseUrl/", "gemma4:31b", "test-key")).complete("시스템", "사용자")

        assertEquals("{\"features\":[]}", content)
        assertEquals("/v1/chat/completions", receivedPath)
        assertEquals("Bearer test-key", receivedAuthorization)
        val body = json.readTree(receivedBody)
        assertEquals("gemma4:31b", body.path("model").asString())
        assertEquals("json_object", body.path("response_format").path("type").asString())
        assertEquals(0, body.path("temperature").asInt())
        assertFalse(body.path("stream").asBoolean())
        assertEquals(
            listOf("system", "user"),
            (0 until 2).map {
                body
                    .path("messages")
                    .path(it)
                    .path("role")
                    .asString()
            },
        )
        assertEquals(
            "사용자",
            body
                .path("messages")
                .path(1)
                .path("content")
                .asString(),
        )
    }

    @Test
    fun `key가 없으면 Authorization 헤더를 보내지 않는다`() {
        respond(200, """{"choices":[{"message":{"content":"{}"}}]}""")

        OpenAiChatClient(OpenAiChatSettings(baseUrl, "gemma4:31b")).complete("시스템", "사용자")

        assertNull(receivedAuthorization)
    }

    @Test
    fun `오류 응답이나 빈 내용은 호출 실패로 던지고 key를 메시지에 넣지 않는다`() {
        respond(401, """{"error":"unauthorized"}""")
        val unauthorized =
            assertFailsWith<LlmCallFailedException> {
                OpenAiChatClient(OpenAiChatSettings(baseUrl, "gemma4:31b", "secret-key")).complete("시스템", "사용자")
            }
        assertTrue(unauthorized.message!!.contains("401"))
        assertFalse(unauthorized.message!!.contains("secret-key"))

        respond(200, """{"choices":[{"message":{"content":""}}]}""")
        assertFailsWith<LlmCallFailedException> { OpenAiChatClient(OpenAiChatSettings(baseUrl, "gemma4:31b")).complete("시스템", "사용자") }
    }

    @Test
    fun `설정의 문자열 표현은 key를 가린다`() {
        assertFalse(OpenAiChatSettings(baseUrl, "gemma4:31b", "secret-key").toString().contains("secret-key"))
    }

    private var responseStatus = 200
    private var responseBody = "{}"

    init {
        server.createContext("/") { exchange ->
            receivedPath = exchange.requestURI.path
            receivedAuthorization = exchange.requestHeaders.getFirst("Authorization")
            receivedBody = exchange.requestBody.readAllBytes().decodeToString()
            val bytes = responseBody.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(responseStatus, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    private fun respond(
        status: Int,
        body: String,
    ) {
        responseStatus = status
        responseBody = body
    }
}
