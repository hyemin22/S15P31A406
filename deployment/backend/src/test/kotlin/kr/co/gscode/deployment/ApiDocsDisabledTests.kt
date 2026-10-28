package kr.co.gscode.deployment

import kr.co.gscode.deployment.mcp.McpToolRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 운영 차트(infra/helm/platform-apps)는 환경 변수로 API 문서를 끕니다(S15P31A406-324).
 * 꺼도 MCP 도구는 OpenAPI 문서가 아니라 컨트롤러 애너테이션([McpToolRegistry])에서 만들므로 그대로여야 합니다.
 */
@IntegrationTest
@TestPropertySource(properties = ["springdoc.api-docs.enabled=false", "springdoc.swagger-ui.enabled=false"])
class ApiDocsDisabledTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val registry: McpToolRegistry,
) {
    @Test
    fun `API 문서를 끄면 문서 주소는 열리지 않고 MCP 도구는 그대로다`() {
        listOf("/v3/api-docs", "/swagger-ui.html").forEach { path ->
            mockMvc.get(path).andExpect { status { isNotFound() } }
        }
        assertNotNull(registry.find("get_rules"))
    }

    @Test
    fun `운영 차트의 환경 변수 이름은 API 문서 설정으로 읽힌다`() {
        val environment = StandardEnvironment()
        environment.propertySources.replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                mapOf("SPRINGDOC_APIDOCS_ENABLED" to "false", "SPRINGDOC_SWAGGERUI_ENABLED" to "false"),
            ),
        )
        ConfigurationPropertySources.attach(environment)

        assertEquals("false", environment.getProperty("springdoc.api-docs.enabled"))
        assertEquals("false", environment.getProperty("springdoc.swagger-ui.enabled"))
    }
}
