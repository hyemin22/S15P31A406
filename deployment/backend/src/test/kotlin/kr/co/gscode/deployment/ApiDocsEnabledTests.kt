package kr.co.gscode.deployment

import kr.co.gscode.deployment.mcp.McpApiTest
import kr.co.gscode.deployment.mcp.McpToolRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals

/**
 * 로컬 개발(bootRun)처럼 API 문서를 켠 경우입니다(S15P31A406-573). 이때만 문서 주소를 토큰 없이 열고,
 * MCP 도구 목록은 문서를 끈 때와 같습니다.
 */
@IntegrationTest
@TestPropertySource(properties = ["springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"])
class ApiDocsEnabledTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val registry: McpToolRegistry,
) {
    @Test
    fun `API 문서를 켜면 문서 주소가 토큰 없이 열린다`() {
        mockMvc.get("/v3/api-docs").andExpect { status { isOk() } }
        mockMvc.get("/swagger-ui/index.html").andExpect { status { isOk() } }
    }

    @Test
    fun `API 문서는 Bearer 인증을 기본으로 표시하고 웹훅만 시크릿 토큰 헤더로 표시한다`() {
        mockMvc.get("/v3/api-docs").andExpect {
            status { isOk() }
            jsonPath("$.components.securitySchemes.bearerAuth.scheme") { value("bearer") }
            jsonPath("$.components.securitySchemes.webhookToken.name") { value("X-GSCode-Webhook-Token") }
            jsonPath("$.security[0].bearerAuth") { exists() }
            jsonPath("$.paths['/api/v1/webhooks/jenkins'].post.security[0].webhookToken") { exists() }
            jsonPath("$.paths['/api/v1/projects/{projectId}'].get.security") { doesNotExist() }
        }
    }

    @Test
    fun `API 문서를 켜도 MCP 도구 목록은 같다`() {
        assertEquals(McpApiTest.EXPECTED_TOOLS, registry.tools.map { it.name }.toSet())
    }
}
