package kr.co.gscode.deployment.mcp

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.util.UriUtils
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpClient
import java.time.Duration

/**
 * MCP 도구 호출을 같은 REST API 호출로 바꿔 실행합니다. 요청한 사람의 인증 헤더를 그대로 넘기므로 권한·검증·오류가 API와 같습니다.
 * API 주소는 `gscode.mcp.api-base-url`이고, 비우면 이 서버(`http://localhost:<포트>`)를 부릅니다. MCP를 다른 서버로 옮겨도 주소만 바꾸면 됩니다.
 */
@Component
class McpToolExecutor(
    private val jsonMapper: JsonMapper,
    private val environment: Environment,
    @Value("\${gscode.mcp.api-base-url:}") private val apiBaseUrl: String,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val restClient =
        restClientBuilder
            // HttpURLConnection 기반 팩토리는 PATCH를 보내지 못하므로 JDK HttpClient를 씁니다.
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()).apply {
                    setReadTimeout(Duration.ofSeconds(30))
                },
            ).build()

    fun call(
        tool: McpToolDefinition,
        arguments: JsonNode,
        forwardedHeaders: Map<String, String>,
    ): McpToolResult {
        val missing = tool.inputs.filter { it.required && arguments.path(it.name).isMissingOrNull() }.map { it.name }
        if (missing.isNotEmpty()) return McpToolResult.error("필수 입력이 없습니다: ${missing.joinToString()}")
        val unknown = arguments.propertyNames().filter { name -> tool.inputs.none { it.name == name } }
        if (unknown.isNotEmpty()) return McpToolResult.error("알 수 없는 입력입니다: ${unknown.joinToString()}")

        val uri = baseUrl() + path(tool, arguments) + query(tool, arguments)
        val body = body(tool, arguments)
        return try {
            restClient
                .method(tool.httpMethod)
                .uri(java.net.URI.create(uri))
                .headers { headers -> forwardedHeaders.forEach { (name, value) -> headers.set(name, value) } }
                .apply { if (body != null) contentType(MediaType.APPLICATION_JSON).body(jsonMapper.writeValueAsString(body)) }
                .accept(MediaType.APPLICATION_JSON)
                .exchange { _, response ->
                    val text = response.bodyTo(String::class.java).orEmpty()
                    toResult(response.statusCode.value(), text)
                }
        } catch (e: RestClientException) {
            log.error("MCP 도구가 API를 부르지 못했습니다. tool={}", tool.name, e)
            McpToolResult.error("플랫폼 API를 부르지 못했습니다. 잠시 후 다시 시도해 주세요.")
        }
    }

    /** API 응답을 도구 결과로 바꿉니다. 오류면 API의 오류 코드와 메시지를 그대로 알려 줍니다. */
    private fun toResult(
        status: Int,
        text: String,
    ): McpToolResult {
        val json = text.takeIf { it.isNotBlank() }?.let { runCatching { jsonMapper.readTree(it) }.getOrNull() }
        if (status >= 400) {
            val error = json?.path("error")
            val code = error?.path("code")?.asString("")?.ifBlank { null }
            val message = error?.path("message")?.asString("")?.ifBlank { null } ?: "요청을 처리하지 못했습니다(HTTP $status)."
            return McpToolResult(isError = true, text = listOfNotNull(code, message).joinToString(" "), structured = json)
        }
        if (json == null) return McpToolResult(isError = false, text = "완료했습니다.", structured = null)
        return McpToolResult(isError = false, text = jsonMapper.writeValueAsString(json), structured = json)
    }

    private fun baseUrl(): String =
        apiBaseUrl.trimEnd('/').ifBlank {
            val port = environment.getProperty("local.server.port") ?: environment.getProperty("server.port", "8080")
            "http://localhost:$port"
        }

    private fun path(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): String =
        tool.inputs
            .filter { it.location == McpInput.Location.PATH }
            .fold(tool.path) { path, input ->
                path.replace("{${input.name}}", UriUtils.encodePathSegment(scalar(arguments.path(input.name)), Charsets.UTF_8))
            }

    /** 쿼리 파라미터입니다. 여러 값은 쉼표로 이어 보냅니다(예: `status=OPERATING,STOPPED`). */
    private fun query(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): String {
        val pairs =
            tool.inputs
                .filter { it.location == McpInput.Location.QUERY && !arguments.path(it.name).isMissingOrNull() }
                .map { input ->
                    val node = arguments.path(input.name)
                    val value = if (node.isArray) node.values().joinToString(",") { scalar(it) } else scalar(node)
                    "${input.name}=${UriUtils.encodeQueryParam(value, Charsets.UTF_8)}"
                }
        return if (pairs.isEmpty()) "" else "?" + pairs.joinToString("&")
    }

    private fun body(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): JsonNode? {
        val fields = tool.inputs.filter { it.location == McpInput.Location.BODY }
        if (fields.isEmpty()) return null
        val body = jsonMapper.createObjectNode()
        fields.forEach { input -> arguments.get(input.name)?.let { body.set(input.name, it) } }
        return body
    }

    private fun scalar(node: JsonNode): String = if (node.isString) node.stringValue() else node.toString()

    private fun JsonNode.isMissingOrNull() = isMissingNode || isNull

    companion object {
        /** API로 넘길 요청 헤더입니다. 운영은 Bearer 토큰, local 프로필은 임시 회원 헤더(`X-Member-Id`)를 씁니다. */
        val FORWARDED_HEADERS = listOf(HttpHeaders.AUTHORIZATION, "X-Member-Id")
    }
}

/** 도구 실행 결과입니다. [structured]는 API가 돌려준 JSON 본문입니다. */
data class McpToolResult(
    val isError: Boolean,
    val text: String,
    val structured: JsonNode?,
) {
    companion object {
        fun error(message: String) = McpToolResult(isError = true, text = message, structured = null)
    }
}
