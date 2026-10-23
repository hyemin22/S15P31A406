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
 * MCP SDK는 처리하지 못한 요청(모르는 메서드 등)에 500과 함께 예외 객체를 스택 트레이스까지 본문에 씁니다.
 * 내부 구조가 드러나지 않도록 `/mcp`의 5xx 응답 본문을 JSON-RPC 내부 오류(-32603) 하나로 바꿉니다. 원인은 서버 로그로 봅니다.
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
            if (wrapper.status >= SERVER_ERROR) {
                wrapper.resetBuffer()
                wrapper.contentType = MediaType.APPLICATION_JSON_VALUE
                wrapper.characterEncoding = Charsets.UTF_8.name()
                wrapper.writer.write(INTERNAL_ERROR_BODY)
                wrapper.writer.flush()
            } else if (wrapper.status == 200) {
                // SDK 자체의 입력 스키마 검증 오류도 업무 API 오류와 같은 힌트 형식으로 맞춥니다.
                val rpc = runCatching { mapper.readTree(wrapper.contentAsByteArray) }.getOrNull() as? ObjectNode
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

    private companion object {
        const val SERVER_ERROR = 500
        const val INTERNAL_ERROR_BODY =
            """{"jsonrpc":"2.0","id":null,"error":{"code":-32603,"message":"요청을 처리하지 못했습니다."}}"""
    }
}
