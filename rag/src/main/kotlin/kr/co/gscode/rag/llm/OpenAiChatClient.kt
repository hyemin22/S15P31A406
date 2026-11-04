package kr.co.gscode.rag.llm

import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** 시스템 지시와 사용자 입력을 보내 LLM의 답 한 개(문자열)를 받습니다. 테스트는 가짜 구현으로 바꿉니다. */
fun interface LlmChat {
    fun complete(
        system: String,
        user: String,
    ): String
}

/**
 * OpenAI 호환 Chat Completions API 연결 설정입니다(ADR 0048).
 * [baseUrl]은 `/chat/completions` 앞까지의 주소입니다. 예: Ollama 클라우드 `https://ollama.com/v1`, 로컬 Ollama `http://localhost:11434/v1`.
 * [apiKey]가 비어 있으면 `Authorization` 헤더를 보내지 않습니다(로컬 Ollama 등).
 */
data class OpenAiChatSettings(
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
    val requestTimeout: Duration = Duration.ofMinutes(2),
) {
    init {
        require(baseUrl.isNotBlank()) { "LLM 주소가 비어 있습니다." }
        require(model.isNotBlank()) { "LLM 모델 이름이 비어 있습니다." }
    }

    /** key가 로그에 남지 않게 가립니다. */
    override fun toString() = "OpenAiChatSettings(baseUrl=$baseUrl, model=$model, apiKey=${if (apiKey.isBlank()) "없음" else "****"})"
}

/**
 * OpenAI 호환 Chat Completions API(`POST {baseUrl}/chat/completions`)를 부릅니다(ADR 0048).
 * Ollama 클라우드·로컬 Ollama·vLLM·OpenAI처럼 같은 형식을 쓰는 서버면 주소·모델·key만 바꿔 씁니다.
 *
 * - 결과를 다시 만들 수 있게 `temperature`를 0으로 두고, JSON 모드(`response_format: json_object`)로 받습니다.
 * - 첫 선택지의 `message.content`를 그대로 돌려줍니다. 생각(thinking) 모델의 추론 내용은 쓰지 않습니다.
 * - HTTP 오류·빈 답은 [LlmCallFailedException]으로 던집니다. key는 예외 메시지에 넣지 않습니다.
 */
class OpenAiChatClient(
    private val settings: OpenAiChatSettings,
    private val json: JsonMapper = JsonMapper.builder().build(),
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(),
) : LlmChat {
    private val endpoint = URI.create(settings.baseUrl.trimEnd('/') + "/chat/completions")

    override fun complete(
        system: String,
        user: String,
    ): String {
        val body =
            json.writeValueAsString(
                mapOf(
                    "model" to settings.model,
                    "messages" to
                        listOf(
                            mapOf("role" to "system", "content" to system),
                            mapOf("role" to "user", "content" to user),
                        ),
                    "temperature" to 0,
                    "response_format" to mapOf("type" to "json_object"),
                    "stream" to false,
                ),
            )
        val request =
            HttpRequest
                .newBuilder(endpoint)
                .timeout(settings.requestTimeout)
                .header("Content-Type", "application/json")
                .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw LlmCallFailedException("LLM이 ${response.statusCode()}로 답했습니다: ${response.body().take(ERROR_BODY_LIMIT)}")
        }
        val content =
            json
                .readTree(response.body())
                .path("choices")
                .path(0)
                .path("message")
                .path("content")
        if (!content.isString || content.asString().isBlank()) throw LlmCallFailedException("LLM 답에 내용(choices[0].message.content)이 없습니다.")
        return content.asString()
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val ERROR_BODY_LIMIT = 300
    }
}

/** LLM 호출이 실패했거나 답을 읽지 못했습니다. 판정하지 못한 것이므로 공개 요청은 ERR-RAG-06으로 거절됩니다. */
class LlmCallFailedException(
    message: String,
) : RuntimeException(message)
