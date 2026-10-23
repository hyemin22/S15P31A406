package kr.co.gscode.deployment.mcp

import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema
import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import tools.jackson.databind.json.JsonMapper

/**
 * AI 코딩 도구(Codex·Claude Code)가 부르는 MCP 서버입니다([ADR 0019](docs/wiki/02-architecture/adr/0019-mcp-tools-from-rest-api.md)).
 *
 * - 프로토콜은 Spring AI MCP 서버(Stateless Streamable HTTP, `/mcp`)가 처리합니다. 설정은 `spring.ai.mcp.server`에 있습니다.
 * - 도구는 [McpToolRegistry]가 [McpApi]를 단 API에서 만들고, [McpToolExecutor]가 같은 API를 같은 인증으로 부릅니다.
 * - 인증은 다른 API와 같습니다(보안 설정이 `/mcp`도 Bearer 토큰으로 막음). AI 도구는 브라우저 동의로 받은 MCP 연결 토큰(대상 `gscode.mcp.resource`)을 씁니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 */
@Configuration(proxyBeanMethods = false)
class McpServerConfiguration {
    /**
     * 자동 설정의 전송 계층과 같지만, 요청 헤더 중 인증 헤더를 도구 실행으로 넘깁니다. 도구는 요청 스레드가 아닌 곳에서 실행되므로
     * 요청 정보를 [McpTransportContext]에 담아 둡니다.
     */
    @Bean
    fun webMvcStatelessServerTransport(
        jsonMapper: JsonMapper,
        properties: McpServerStreamableHttpProperties,
    ): WebMvcStatelessServerTransport =
        WebMvcStatelessServerTransport
            .builder()
            .jsonMapper(JacksonMcpJsonMapper(jsonMapper))
            .messageEndpoint(properties.mcpEndpoint)
            .contextExtractor { request ->
                McpTransportContext.create(
                    McpToolExecutor.FORWARDED_HEADERS
                        .mapNotNull { header -> request.headers().firstHeader(header)?.let { header to it } }
                        .toMap() +
                        mapOf(
                            "gscode.connectionId" to
                                (
                                    (SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken)?.token?.getClaimAsString(
                                        PlatformClaims.SESSION_ID,
                                    )
                                        ?: "local"
                                ),
                        ),
                )
            }.build()

    /** [McpApi]를 단 API마다 도구 하나를 등록합니다. */
    @Bean
    fun mcpToolSpecifications(
        registry: McpToolRegistry,
        executor: McpToolExecutor,
        jsonMapper: JsonMapper,
        limiter: McpRateLimiter,
        responses: McpResponsePolicy,
    ): List<SyncToolSpecification> {
        val mcpJsonMapper = JacksonMcpJsonMapper(jsonMapper)
        return registry.tools.map { tool ->
            SyncToolSpecification
                .builder()
                .tool(
                    McpSchema.Tool
                        .builder()
                        .name(tool.name)
                        .description("${tool.annotation.description} (${tool.annotation.apiId})".take(4096))
                        .meta(mapOf("anthropic/requiresUserInteraction" to tool.annotation.requiresUserInteraction))
                        .inputSchema(mcpJsonMapper, jsonMapper.writeValueAsString(tool.inputSchema))
                        .annotations(
                            McpSchema.ToolAnnotations
                                .builder()
                                .readOnlyHint(tool.annotation.readOnly)
                                .destructiveHint(tool.annotation.destructive)
                                .openWorldHint(false)
                                .build(),
                        ).build(),
                ).callHandler { context, request ->
                    val headers =
                        McpToolExecutor.FORWARDED_HEADERS
                            .mapNotNull { header -> (context.get(header) as? String)?.let { header to it } }
                            .toMap()
                    val retryAfter = limiter.retryAfter(context.get("gscode.connectionId") as? String ?: "local")
                    val outcome =
                        if (retryAfter != null) {
                            responses.error(
                                "ERR-MCP-01",
                                "MCP 도구 호출 한도를 넘었습니다.",
                                "$retryAfter 초 후 다시 요청하세요.",
                                true,
                                retryAfterSeconds = retryAfter,
                            )
                        } else {
                            executor.call(tool, jsonMapper.valueToTree(request.arguments().orEmpty()), headers)
                        }
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(outcome.text)
                        .apply {
                            outcome.structured
                                ?.takeIf { it.isObject }
                                ?.let { structuredContent(jsonMapper.convertValue(it, Map::class.java)) }
                        }.isError(outcome.isError)
                        .build()
                }.build()
        }
    }
}
