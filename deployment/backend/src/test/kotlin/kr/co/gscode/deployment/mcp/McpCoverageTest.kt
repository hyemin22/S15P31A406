package kr.co.gscode.deployment.mcp

import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * API/MCP 공통 노출 규칙을 확인합니다([ADR 0019](docs/wiki/02-architecture/adr/0019-mcp-tools-from-rest-api.md)).
 * 새 API를 만들고 [McpApi]이나 [McpExcluded]를 달지 않았거나, API 명세의 MCP Tool 칸을 고치지 않으면 이 테스트가 실패합니다.
 */
@IntegrationTest
class McpCoverageTest(
    @Autowired @Qualifier("requestMappingHandlerMapping") private val handlerMapping: RequestMappingHandlerMapping,
    @Autowired private val registry: McpToolRegistry,
) {
    @Test
    fun `모든 플랫폼 API는 MCP 도구이거나 제외 사유가 있다`() {
        val unmarked =
            handlerMapping.handlerMethods
                .filter { (info, _) -> info.patternValues.any { it.startsWith("/api/v1/") } }
                .filter { (_, method) ->
                    !method.hasMethodAnnotation(McpApi::class.java) &&
                        !method.hasMethodAnnotation(McpExcluded::class.java) &&
                        !method.beanType.isAnnotationPresent(McpExcluded::class.java)
                }.map { (info, method) -> "${info.methodsCondition.methods} ${info.patternValues} ${method.shortLogMessage}" }

        assertTrue(unmarked.isEmpty(), "@McpApi 또는 @McpExcluded가 없는 API: $unmarked")
    }

    @Test
    fun `MCP 도구 이름은 API 명세의 MCP Tool 칸과 같다`() {
        val spec = apiSpecMcpTools()
        val mismatched =
            registry.tools.mapNotNull { tool ->
                val documented = spec[tool.annotation.apiId] ?: fail("API 명세에 ${tool.annotation.apiId} 행이 없거나 MCP Tool 칸이 없습니다.")
                "${tool.annotation.apiId}: 코드 ${tool.name}, 명세 $documented".takeIf { documented != tool.name }
            }

        assertTrue(mismatched.isEmpty(), "API 명세의 MCP Tool 칸을 고쳐 주세요: $mismatched")
    }

    @Test
    fun `도구 이름은 영문 소문자와 밑줄이고 설명이 있다`() {
        registry.tools.forEach { tool ->
            assertTrue(tool.name.matches(Regex("[a-z]+(_[a-z]+)+")), "도구 이름 형식: ${tool.name}")
            assertTrue(tool.annotation.description.isNotBlank(), "도구 설명이 없습니다: ${tool.name}")
            assertTrue(!(tool.annotation.readOnly && tool.annotation.destructive), "조회 도구는 destructive일 수 없습니다: ${tool.name}")
        }
        assertEquals(
            registry.tools.size,
            registry.tools
                .map { it.name }
                .toSet()
                .size,
        )
    }

    @Test
    fun `삭제와 이관은 제외하고 공개 요청은 호출마다 사용자 확인을 표시한다`() {
        assertTrue(registry.tools.none { it.name in setOf("delete_project", "transfer_project") })
        assertTrue(
            registry.tools
                .single { it.name == "request_release_deploy" }
                .annotation.requiresUserInteraction,
        )
        assertTrue(
            registry.tools
                .single { it.name == "request_dev_deploy" }
                .annotation.destructive,
        )
    }

    @Test
    fun `썸네일은 파일 없이 부르는 자동 촬영만 도구로 열고 상태를 바꾸는 도구로 표시한다`() {
        val thumbnailTools = registry.tools.filter { it.path.contains("/thumbnail") }

        assertEquals(listOf("capture_thumbnail"), thumbnailTools.map { it.name })
        assertEquals("POST", thumbnailTools.single().httpMethod.name())
        assertTrue(thumbnailTools.single().annotation.destructive)
    }

    /** API 명세 표에서 `ID → MCP Tool` 칸을 읽습니다. 표마다 머리글에서 MCP Tool 칸의 위치를 찾습니다. */
    private fun apiSpecMcpTools(): Map<String, String> {
        val lines = Files.readAllLines(Path.of("../../docs/wiki/02-architecture/api-spec.md"))
        val tools = mutableMapOf<String, String>()
        var mcpColumn = -1
        lines.forEach { line ->
            if (!line.startsWith("|")) {
                mcpColumn = -1
                return@forEach
            }
            val cells = line.trim('|').split("|").map { it.trim() }
            if (cells.firstOrNull() == "ID") {
                mcpColumn = cells.indexOf("MCP Tool")
                return@forEach
            }
            if (mcpColumn < 0 || cells.size <= mcpColumn) return@forEach
            val name = cells[mcpColumn].trim('`')
            if (name.isNotBlank()) tools[cells.first()] = name
        }
        return tools
    }
}
