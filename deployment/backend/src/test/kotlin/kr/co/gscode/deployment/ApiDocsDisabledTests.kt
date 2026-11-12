package kr.co.gscode.deployment

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.mcp.McpApiTest
import kr.co.gscode.deployment.mcp.McpToolRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * API 문서는 기본으로 꺼져 있습니다(S15P31A406-573). 운영 차트·이미지에 따로 끄는 설정이 없어도 문서 주소가 열리지 않아야 합니다.
 * 꺼도 MCP 도구는 OpenAPI 문서가 아니라 컨트롤러 애너테이션([McpToolRegistry])에서 만들므로 그대로여야 합니다.
 */
@IntegrationTest
class ApiDocsDisabledTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val registry: McpToolRegistry,
) {
    @Test
    fun `기본 설정에서 API 문서 주소는 토큰 없이 열리지 않고 토큰이 있어도 없다`() {
        listOf("/v3/api-docs", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/index.html").forEach { path ->
            mockMvc.get(path).andExpect { status { isUnauthorized() } }
            mockMvc
                .get(path) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
                .andExpect { status { isNotFound() } }
        }
    }

    @Test
    fun `API 문서를 꺼도 MCP 도구는 그대로다`() {
        // MCP 연결로 받는 tools/list는 기본 설정(문서 꺼짐)에서 McpApiTest가 확인합니다.
        assertEquals(McpApiTest.EXPECTED_TOOLS, registry.tools.map { it.name }.toSet())
        assertNotNull(registry.find("get_rules"))
    }

    @Test
    fun `환경 변수 이름은 API 문서 설정으로 읽힌다`() {
        // 로컬 bootRun은 true, 운영 차트는 false로 넣습니다.
        listOf("true", "false").forEach { value ->
            val environment = StandardEnvironment()
            environment.propertySources.replace(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                SystemEnvironmentPropertySource(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    mapOf("SPRINGDOC_APIDOCS_ENABLED" to value, "SPRINGDOC_SWAGGERUI_ENABLED" to value),
                ),
            )
            ConfigurationPropertySources.attach(environment)

            assertEquals(value, environment.getProperty("springdoc.api-docs.enabled"))
            assertEquals(value, environment.getProperty("springdoc.swagger-ui.enabled"))
        }
    }
}
