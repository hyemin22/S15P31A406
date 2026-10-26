package kr.co.gscode.deployment.global.auth

import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import tools.jackson.databind.json.JsonMapper

/** DB나 외부 서버 없이 실제 보안 필터 두 개를 통과시켜 서비스 JWT와 사용자 JWT의 경계를 검증합니다. */
@SpringJUnitWebConfig(DeploymentInternalSecurityTest.Config::class)
class DeploymentInternalSecurityTest {
    @Autowired private lateinit var context: WebApplicationContext
    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).build()
    }

    @Test
    fun `등록된 ops 토큰은 내부 API의 조회와 변경 요청을 통과한다`() {
        for (method in listOf("GET", "POST", "PUT", "PATCH", "DELETE")) {
            mvc
                .perform(
                    request(
                        HttpMethod.valueOf(method),
                        "/internal/probe?env=DEV",
                    ).header(HttpHeaders.AUTHORIZATION, "Bearer $currentToken"),
                ).andExpect(status().isOk())
                .andExpect(jsonPath("$.caller").value("ops-backend"))
        }
    }

    @Test
    fun `무인증과 사용자 토큰 및 다른 용도 또는 교체된 서비스 토큰은 내부 API에서 거절한다`() {
        val rejected =
            listOf(
                null,
                "not-a-jwt",
                TestPlatformJwts.accessToken(1, setOf(PlatformRole.ADMIN)),
                TestPlatformJwts.accessToken(1) { audience(listOf("https://deploy.test.gscode/mcp")) },
                serviceToken(),
            ) + InstrumentationPurpose.entries.filter { it != InstrumentationPurpose.OPS_DEPLOYMENT_INTERNAL }.map { serviceToken(it) }
        for (token in rejected) {
            mvc.get("/internal/probe") { token?.let { header(HttpHeaders.AUTHORIZATION, "Bearer $it") } }.andExpect {
                status { isUnauthorized() }
                header { string(HttpHeaders.WWW_AUTHENTICATE, "Bearer") }
                jsonPath("$.error.code") { value("ERR-COMMON-02") }
            }
        }
    }

    @Test
    fun `ops 토큰은 사용자 API와 MCP를 호출할 수 없다`() {
        for (path in listOf("/api/v1/probe", "/api/v1/admin/probe", "/mcp")) {
            mvc.get(path) { header(HttpHeaders.AUTHORIZATION, "Bearer $currentToken") }.andExpect { status { isUnauthorized() } }
        }
        mvc.get("/api/v1/probe") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect { status { isOk() } }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import(JwtSecurityConfiguration::class, ProbeController::class)
    class Config {
        @Bean
        fun jsonMapper(): JsonMapper = JsonMapper.builder().build()

        @Bean
        fun mcpResourceProperties() = McpResourceProperties(resource = "https://deploy.test.gscode/mcp")
    }

    @TestComponent
    @RestController
    class ProbeController {
        @RequestMapping("/internal/probe")
        fun internal(
            @AuthenticationPrincipal jwt: Jwt,
        ) = mapOf("caller" to jwt.subject)

        @RequestMapping("/api/v1/probe")
        fun user() = mapOf("ok" to true)
    }

    companion object {
        private val currentToken = serviceToken()

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("gscode.auth.jwt.issuer") { TestPlatformJwts.ISSUER }
            registry.add("gscode.auth.jwt.audience") { TestPlatformJwts.AUDIENCE }
            registry.add("gscode.auth.jwt.public-key-location") { TestPlatformJwts.publicKeyLocation }
            registry.add("gscode.auth.jwt.additional-audiences") { "https://deploy.test.gscode/mcp" }
            registry.add("gscode.internal-api.token") { currentToken }
        }

        internal fun serviceToken(
            purpose: InstrumentationPurpose = InstrumentationPurpose.OPS_DEPLOYMENT_INTERNAL,
            customize: JwtClaimsSet.Builder.() -> Unit = {},
        ): String =
            TestPlatformJwts.accessToken(1) {
                subject(purpose.subject)
                audience(listOf(purpose.audience))
                claim("token_use", "instrumentation")
                claim("scope", purpose.scope)
                claims {
                    it.remove("roles")
                    it.remove("sid")
                }
                apply(customize)
            }
    }
}
