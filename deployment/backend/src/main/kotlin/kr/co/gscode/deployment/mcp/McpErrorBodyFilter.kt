package kr.co.gscode.deployment.mcp

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingResponseWrapper
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

/**
 * MCP SDK는 처리하지 못한 요청(모르는 메서드 등)에 500을, 읽지 못한 요청(JSON이 아님, 응답 메시지 등)에 400을 주면서
 * 예외 객체(`McpError`)를 스택 트레이스·내부 클래스 이름까지 본문에 씁니다(S15P31A406-577, P-01).
 * 내부 구조가 드러나지 않도록 `/mcp`의 오류 응답(4xx·5xx) 본문이 JSON-RPC 응답 형식이 아니면 JSON-RPC 오류 하나로 바꿉니다.
 * 상태 200의 JSON-RPC 내부 오류(-32603)도 예외 메시지가 실릴 수 있어 메시지를 일반 문구로 바꿉니다. 원인은 서버 로그로 봅니다.
 */
@Component
class McpErrorBodyFilter(
    private val properties: McpServerStreamableHttpProperties,
    private val mapper: JsonMapper,
    private val responses: McpResponsePolicy,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI != properties.mcpEndpoint

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val wrapper = ContentCachingResponseWrapper(response)
        try {
            filterChain.doFilter(request, wrapper)
        } finally {
            val rpc = runCatching { mapper.readTree(wrapper.contentAsByteArray) }.getOrNull() as? ObjectNode
            if (wrapper.status >= SERVER_ERROR) {
                writeError(wrapper, INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
            } else if (wrapper.status >= CLIENT_ERROR) {
                // 본문이 없거나(Accept 누락 등) 이미 JSON-RPC 응답이면 그대로 둡니다. 예외 객체를 직렬화한 본문만 바꿉니다.
                if (wrapper.contentSize > 0 && (rpc == null || !rpc.has("jsonrpc") || rpc.has("stackTrace"))) {
                    val code =
                        rpc
                            ?.path("jsonRpcError")
                            ?.path("code")
                            ?.takeIf { it.isInt }
                            ?.asInt() ?: INVALID_REQUEST
                    writeError(wrapper, code, INVALID_REQUEST_MESSAGE)
                }
            } else if (wrapper.status == 200) {
                // 도구 실행 중 예외는 SDK가 예외 메시지를 그대로 실은 -32603으로 답하므로 메시지를 일반 문구로 바꿉니다.
                val rpcError = rpc?.path("error") as? ObjectNode
                if (rpcError?.path("code")?.asInt(0) == INTERNAL_ERROR) {
                    rpcError.put("message", INTERNAL_ERROR_MESSAGE)
                    rpcError.remove("data")
                    wrapper.resetBuffer()
                    wrapper.outputStream.write(mapper.writeValueAsBytes(rpc))
                }
                // SDK 자체의 입력 스키마 검증 오류도 업무 API 오류와 같은 힌트 형식으로 맞춥니다.
                val result = rpc?.path("result")
                if (result?.path("isError")?.asBoolean() == true &&
                    result
                        .path("structuredContent")
                        .path("error")
                        .path("hint")
                        .isMissingNode
                ) {
                    val message =
                        result
                            .path("content")
                            .values()
                            .firstOrNull()
                            ?.path("text")
                            ?.asString()
                            .orEmpty()
                    val error =
                        responses.error(
                            "ERR-COMMON-01",
                            message.ifBlank { "도구 입력이 올바르지 않습니다." },
                            "도구 입력 스키마의 필수 값과 허용 필드를 확인해 수정하세요.",
                            false,
                        )
                    val replacement = mapper.createObjectNode().put("isError", true)
                    replacement
                        .putArray("content")
                        .addObject()
                        .put("type", "text")
                        .put("text", error.text)
                    replacement.set("structuredContent", error.structured)
                    rpc.set("result", replacement)
                    wrapper.resetBuffer()
                    wrapper.outputStream.write(mapper.writeValueAsBytes(rpc))
                }
            }
            wrapper.copyBodyToResponse()
        }
    }

    /** 응답 본문을 id 없는 JSON-RPC 오류 하나로 바꿉니다. 요청을 읽지 못했을 수 있어 id는 null입니다. */
    private fun writeError(
        wrapper: ContentCachingResponseWrapper,
        code: Int,
        message: String,
    ) {
        val body = mapper.createObjectNode().put("jsonrpc", "2.0").putNull("id")
        body.putObject("error").put("code", code).put("message", message)
        wrapper.resetBuffer()
        wrapper.contentType = MediaType.APPLICATION_JSON_VALUE
        wrapper.characterEncoding = Charsets.UTF_8.name()
        wrapper.outputStream.write(mapper.writeValueAsBytes(body))
    }

    private companion object {
        const val CLIENT_ERROR = 400
        const val SERVER_ERROR = 500

        /** JSON-RPC 2.0 오류 코드: 잘못된 요청, 내부 오류 */
        const val INVALID_REQUEST = -32600
        const val INTERNAL_ERROR = -32603
        const val INVALID_REQUEST_MESSAGE = "요청 형식이 올바르지 않습니다."
        const val INTERNAL_ERROR_MESSAGE = "요청을 처리하지 못했습니다."
    }
}
