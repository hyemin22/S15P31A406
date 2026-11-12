package kr.co.gscode.deployment.plugin

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.auth.JwtCurrentMemberProvider
import kr.co.gscode.deployment.global.auth.JwtSecurityConfiguration
import kr.co.gscode.deployment.global.error.GlobalExceptionHandler
import kr.co.gscode.deployment.mcp.McpResourceProperties
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringJUnitWebConfig(LauncherDownloadSecurityTest.Config::class)
class LauncherDownloadSecurityTest {
    private val requestId = "57aca2ea-8c12-4f32-a342-2e842c3bc0e1"
    private val verifier = "v".repeat(43)
    private val challenge =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(verifier.toByteArray()),
        )

    @Test
    fun installerIdentityUsesOnlyItsScopedTicketAndRejectsMissingExpiredAndQueryTokens() {
        val tickets = context.getBean(LauncherDownloadTickets::class.java)
        val token = tickets.issueIdentity(7, requestId, challenge).ticket
        mvc
            .post(LauncherDownloadTickets.IDENTITY_PATH) {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", token)
                param("requestId", requestId)
                param("verifier", verifier)
                param("memberId", "999")
            }.andExpect {
                status { isOk() }
                header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                jsonPath("$.data.name") { value("테스트 직원") }
                jsonPath("$.data.email") { value("employee-7@example.test") }
                jsonPath("$.data.employeeNo") { doesNotExist() }
            }
        mvc
            .post(LauncherDownloadTickets.IDENTITY_PATH) {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", "invalid")
                param("requestId", requestId)
                param("verifier", verifier)
            }.andExpect { status { isForbidden() } }
        mvc.get(LauncherDownloadTickets.IDENTITY_PATH).andExpect { status { isUnauthorized() } }
        mvc
            .post(LauncherDownloadTickets.IDENTITY_PATH + "?ticket=" + token) {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", token)
                param("requestId", requestId)
                param("verifier", verifier)
            }.andExpect { status { isBadRequest() } }
        clock.now = clock.now.plusSeconds(LauncherDownloadTickets.IDENTITY_SECONDS)
        mvc
            .post(LauncherDownloadTickets.IDENTITY_PATH) {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", token)
                param("requestId", requestId)
                param("verifier", verifier)
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun identityIssuanceRequiresCurrentBrowserLoginAndOnlyBindsTheRequestedProof() {
        val input = """{"requestId":"$requestId","challenge":"$challenge"}"""
        mvc
            .post(LauncherDownloadTickets.IDENTITY_TICKETS_PATH) {
                contentType = MediaType.APPLICATION_JSON
                content = input
            }.andExpect { status { isUnauthorized() } }
        val issued =
            mvc
                .post(LauncherDownloadTickets.IDENTITY_TICKETS_PATH) {
                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(7))
                    contentType = MediaType.APPLICATION_JSON
                    content = input
                }.andExpect {
                    status { isOk() }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                }.andReturn()
                .response
        val token =
            mapper
                .readTree(issued.contentAsString)
                .path("data")
                .path("ticket")
                .asString()
        kotlin.test.assertEquals(7, context.getBean(LauncherDownloadTickets::class.java).verifyIdentity(token, requestId, verifier))
        mvc
            .post(LauncherDownloadTickets.IDENTITY_PATH) {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", token)
                param("requestId", requestId)
                param("verifier", "x".repeat(43))
            }.andExpect { status { isForbidden() } }
        mvc
            .post("/api/v1/plugins/gscode/installer-identity") {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("ticket", token)
            }.andExpect { status { isUnauthorized() } }
    }

    @Autowired private lateinit var context: WebApplicationContext

    @Autowired private lateinit var clock: TicketClock

    @Autowired private lateinit var mapper: JsonMapper
    private lateinit var mvc: MockMvc

    private fun nativeDownload(ticket: String) =
        mvc.post(LauncherDownloadTickets.PATH) {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            param("ticket", ticket)
        }

    @BeforeEach fun setup() {
        clock.now = java.time.Instant.parse("2026-11-04T00:00:00Z")
        mvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).build()
    }

    @Test fun bearerIsRequiredForIssuingAndLegacyDownloads() {
        mvc.post("/api/v1/plugins/gscode/download-tickets").andExpect { status { isUnauthorized() } }
        mvc
            .post("/api/v1/plugins/gscode/download-tickets") {
                header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token")
            }.andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/plugins/gscode/download?format=exe").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/plugins/gscode/download").andExpect { status { isUnauthorized() } }
        mvc.get(LauncherDownloadTickets.PATH).andExpect { status { isUnauthorized() } }
        mvc
            .post("/api/v1/plugins/other/download-tickets") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1))
            }.andExpect { status { isNotFound() } }
    }

    @Test fun nativeDownloadRequiresScopedTicketAndNeverAttachesErrorBody() {
        nativeDownload("invalid").andExpect {
            status { isForbidden() }
            header { doesNotExist(HttpHeaders.CONTENT_DISPOSITION) }
            header { string("X-Frame-Options", "SAMEORIGIN") }
            jsonPath("$.error.code") { value("ERR-PLUGIN-03") }
        }
        val response =
            mvc
                .post("/api/v1/plugins/gscode/download-tickets") {
                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1))
                }.andExpect {
                    status { isOk() }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                }.andReturn()
                .response
        val issuedTicket =
            mapper
                .readTree(response.contentAsString)
                .path("data")
                .path("ticket")
                .asString()
        val url =
            mapper
                .readTree(response.contentAsString)
                .path("data")
                .path("downloadUrl")
                .asString()
        assertFalse(url.contains("Bearer") || url.contains("access_token") || url.contains(issuedTicket))
        repeat(2) {
            val file =
                nativeDownload(issuedTicket)
                    .andExpect {
                        status { isOk() }
                        header { string(HttpHeaders.CONTENT_TYPE, "application/vnd.microsoft.portable-executable") }
                        header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                        header { string("X-Content-Type-Options", "nosniff") }
                    }.andReturn()
                    .response
            assertTrue(file.contentAsByteArray.take(2) == listOf(77.toByte(), 90.toByte()))
            assertTrue(file.getHeader(HttpHeaders.CONTENT_DISPOSITION).orEmpty().endsWith(".exe\""))
        }
        mvc.post("$url?ticket=$issuedTicket") { contentType = MediaType.APPLICATION_FORM_URLENCODED }.andExpect {
            status { isBadRequest() }
            header { doesNotExist(HttpHeaders.CONTENT_DISPOSITION) }
        }
        clock.now = clock.now.plusSeconds(120)
        nativeDownload(issuedTicket).andExpect {
            status { isForbidden() }
            header { doesNotExist(HttpHeaders.CONTENT_DISPOSITION) }
            header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
            jsonPath("$.error.code") { value("ERR-PLUGIN-03") }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import(
        JwtSecurityConfiguration::class,
        LauncherDownloadSecurity::class,
        PluginController::class,
        LauncherGitIdentityController::class,
        GlobalExceptionHandler::class,
    )
    class Config {
        @Bean fun jsonMapper(): JsonMapper = JsonMapper.builder().build()

        @Bean fun clock() = TicketClock()

        @Bean fun member(): CurrentMemberProvider = JwtCurrentMemberProvider()

        @Bean fun mcp() = McpResourceProperties(resource = "https://portal.example.test/mcp")

        @Bean fun tickets(clock: TicketClock) = LauncherDownloadTickets("fixture-shared-download-key-32-bytes-minimum", clock)

        @Bean
        fun identities(tickets: LauncherDownloadTickets): LauncherGitIdentityService {
            val members = org.mockito.Mockito.mock(kr.co.gscode.deployment.member.repository.MemberRepository::class.java)
            org.mockito.Mockito.`when`(members.findById(org.mockito.ArgumentMatchers.anyLong())).thenAnswer { invocation ->
                val id = invocation.getArgument<Long>(0)
                java.util.Optional.of(
                    kr.co.gscode.deployment.member.domain.Member(
                        id,
                        "테스트 직원",
                        kr.co.gscode.deployment.member.domain.MemberRole.DEVELOPER,
                        kr.co.gscode.deployment.member.domain.MemberStatus.ACTIVE,
                        "employee-$id@example.test",
                    ),
                )
            }
            return LauncherGitIdentityService(tickets, members)
        }

        @Bean fun bundles(
            mapper: JsonMapper,
            mcp: McpResourceProperties,
        ): PluginBundleService {
            val bytes =
                ByteArray(128).apply {
                    this[0] = 77
                    this[1] = 90
                    this[60] = 64
                    this[64] = 80
                    this[65] = 69
                }
            lateinit var service: PluginBundleService
            val store =
                LauncherInstallerStore { version, source ->
                    val metadata =
                        mapOf(
                            "launcherVersion" to version,
                            "pluginVersion" to service.list().single().version,
                            "sourceSha256" to source,
                            "sha256" to PluginBundleService.sha256(bytes),
                            "portalUrl" to "https://portal.example.test",
                            "mcpUrl" to mcp.resource,
                            "gitlabUrl" to "https://git.example.test",
                        )
                    LauncherArtifact(mapper.writeValueAsBytes(metadata), bytes)
                }
            service =
                PluginBundleService(
                    mapper,
                    GitLabProperties(baseUrl = "https://git.example.test"),
                    mcp,
                    "https://portal.example.test",
                    "",
                    store,
                )
            return service
        }
    }

    companion object {
        @JvmStatic @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("gscode.auth.jwt.issuer") { TestPlatformJwts.ISSUER }
            registry.add("gscode.auth.jwt.audience") { TestPlatformJwts.AUDIENCE }
            registry.add("gscode.auth.jwt.public-key-location") { TestPlatformJwts.publicKeyLocation }
        }
    }
}
