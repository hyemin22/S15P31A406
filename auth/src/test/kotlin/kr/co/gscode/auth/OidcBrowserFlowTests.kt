package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.oidc.ConcurrentOidcRequestRepository
import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.session.service.BrowserLoginGrant
import kr.co.gscode.auth.session.service.RefreshGrant
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.nullable
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import java.net.URI
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get as requestGet

// 외부 저장소는 대체하되 코드 교환·PKCE·서명·OIDC 검증은 실제 SecurityFilterChain과 합성 HTTP 서버로 실행합니다.
@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=never",
        "auth.access-cache.maintenance-enabled=false",
        "auth.mcp.enabled=true",
        "auth.mcp.cleanup-initial-delay=PT24H",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
class OidcBrowserFlowTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var requests: ConcurrentOidcRequestRepository

    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @MockitoBean lateinit var sessions: SessionService

    @MockitoBean lateinit var access: AppAccessService

    @MockitoBean lateinit var flows: AppLoginFlowRepository

    @MockitoBean lateinit var jdbc: JdbcTemplate

    @MockitoBean lateinit var dataSource: javax.sql.DataSource

    @MockitoBean lateinit var redis: StringRedisTemplate

    private data class Started(
        val session: MockHttpSession,
        val authorization: OAuth2AuthorizationRequest,
    )

    @BeforeEach
    fun configure() {
        given(registrations.findByRegistrationId(OidcProperties.REGISTRATION_ID)).willReturn(TestOidc.registration())
        given(sessions.browserLogin(anyString(), anyString(), anyString(), anyString(), nullable(String::class.java)))
            .willReturn(
                BrowserLoginGrant(
                    "a".repeat(64),
                    Instant.now().plusSeconds(300),
                    RefreshGrant("synthetic-refresh", Instant.now().plusSeconds(300), "a".repeat(64)),
                ),
            )
    }

    @Test
    fun mcpAuthorizationServerKeepsItsOwnIssuerAlongsideEntraOidcLogin() {
        mvc.get("/.well-known/oauth-authorization-server").andExpect {
            status { isOk() }
            jsonPath("$.issuer") { value("https://localhost:8082") }
            jsonPath("$.authorization_endpoint") { value("https://localhost:8082/oauth2/authorize") }
        }
    }

    private fun start(
        appState: String? = null,
        existing: MockHttpSession? = null,
        browserCookie: Cookie? = null,
    ): Started {
        appState?.let { given(flows.find(it)).willReturn(AppLoginFlow("sales.dev.gscode.co.kr", "/dashboard")) }
        val result =
            mvc
                .get(OidcProperties.START_PATH) {
                    if (appState != null) param("appState", appState)
                    if (existing != null) session = existing
                    if (browserCookie != null) cookie(browserCookie)
                }.andReturn()
        assertEquals(302, result.response.status)
        val query = TestOidc.query(URI(assertNotNull(result.response.redirectedUrl)).rawQuery)
        result.request.setParameter("state", assertNotNull(query["state"]))
        return Started(result.request.session as MockHttpSession, assertNotNull(requests.loadAuthorizationRequest(result.request)))
    }

    private fun complete(
        started: Started,
        variant: TestOidc.Variant = TestOidc.Variant(),
        code: String? = null,
        state: String? = null,
    ): MvcResult =
        mvc
            .perform(
                requestGet(TestOidc.CALLBACK_PATH)
                    .secure(true)
                    .with {
                        it.apply {
                            scheme = "https"
                            serverPort = 443
                        }
                    }.session(started.session)
                    .param("state", state ?: requireNotNull(started.authorization.state))
                    .param("code", code ?: TestOidc.code(started.authorization, variant)),
            ).andReturn()

    @Test
    fun existingLoginLinkStartsOidcWithPkceNonceAndAccountReconfirmation() {
        mvc.get("/api/v1/auth/sso/login").andExpect {
            status { isFound() }
            redirectedUrl(OidcProperties.START_PATH)
        }
        val started = start()
        assertEquals("code", started.authorization.responseType.value)
        assertEquals("S256", started.authorization.additionalParameters["code_challenge_method"])
        assertEquals("query", started.authorization.additionalParameters["response_mode"])
        assertEquals("login", started.authorization.additionalParameters["prompt"])
        assertNotNull(started.authorization.additionalParameters["nonce"])
        assertNotNull(started.authorization.attributes["code_verifier"])
    }

    @Test
    fun verifiedOidcIdentityCreatesExistingPlatformSessionAndReturnsWithoutTokenInUrl() {
        val result = complete(start())
        assertEquals(302, result.response.status)
        assertEquals("https://gscode.localhost:5173/auth/callback", result.response.redirectedUrl)
        assertTrue(
            result.response.getHeaders("Set-Cookie").any {
                it.startsWith(BrowserCookies.NAME + "=") &&
                    it.contains("HttpOnly") &&
                    it.contains("Secure")
            },
        )
        verify(
            sessions,
        ).browserLogin(
            "00000000-0000-4000-8000-000000000003",
            "Synthetic User",
            "synthetic@example.invalid",
            "synthetic-001",
            null,
        )
        assertEquals("no-store", result.response.getHeader("Cache-Control"))
        assertNull(result.request.session.getAttribute("SPRING_SECURITY_CONTEXT"))
    }

    @Test
    fun badSignatureIssuerAudienceExpiryNonceTenantAndMissingRequiredClaimsAreRejected() {
        val variants =
            listOf(
                TestOidc.Variant(invalidSignature = true),
                TestOidc.Variant(unsigned = true),
                TestOidc.Variant(issuer = "https://other.example.invalid"),
                TestOidc.Variant(audience = "other-client"),
                TestOidc.Variant(expired = true),
                TestOidc.Variant(wrongNonce = true),
                TestOidc.Variant(tenant = "00000000-0000-4000-8000-000000000099"),
                TestOidc.Variant(missingClaim = "oid"),
                TestOidc.Variant(missingClaim = "email"),
                TestOidc.Variant(missingClaim = "employeeNo"),
            )
        for (variant in variants) {
            val result = complete(start(), variant)
            assertEquals(401, result.response.status, variant.toString())
            assertTrue(result.response.contentAsString.contains("ERR-AUTH-01"))
            assertTrue(result.response.getHeaders("Set-Cookie").isEmpty())
        }
        verifyNoInteractions(sessions)
    }

    @Test
    fun wrongStateUnsolicitedResponseAndReplayAreRejected() {
        val started = start()
        val code = TestOidc.code(started.authorization)
        assertEquals(401, complete(started, code = code, state = "wrong-state").response.status)
        assertEquals(302, complete(started, code = code).response.status)
        assertEquals(401, complete(started, code = code).response.status)
        val unsolicited = mvc.get("${TestOidc.CALLBACK_PATH}?state=unsolicited&code=unknown").andReturn()
        assertEquals(401, unsolicited.response.status)
    }

    @Test
    fun twoTabsCompleteInReverseOrderAndReturnToTheirOwnApp() {
        val first = start("1".repeat(64))
        val second = start("2".repeat(64), first.session)
        for ((started, state) in listOf(second to "2".repeat(64), first to "1".repeat(64))) {
            val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=$state&code=synthetic"
            given(access.login(state, "a".repeat(64))).willReturn(target)
            val result = complete(started)
            assertEquals(302, result.response.status)
            assertEquals(target, result.response.redirectedUrl)
        }
    }

    @Test
    fun failedLoginConsumesOnlyThatTabsRequest() {
        val first = start("3".repeat(64))
        val second = start("4".repeat(64), first.session)
        assertEquals(401, complete(first, TestOidc.Variant(wrongNonce = true)).response.status)
        val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=second"
        given(access.login("4".repeat(64), "a".repeat(64))).willReturn(target)
        assertEquals(target, complete(second).response.redirectedUrl)
        assertEquals(401, complete(first).response.status)
    }

    @Test
    fun simultaneousReplayHasExactlyOneWinner() {
        val started = start()
        val code = TestOidc.code(started.authorization)
        val barrier = CyclicBarrier(2)
        val statuses =
            Executors.newFixedThreadPool(2).use { pool ->
                (1..2)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await()
                                complete(started, code = code).response.status
                            },
                        )
                    }.map { it.get() }
                    .sorted()
            }
        assertEquals(listOf(302, 401), statuses)
    }

    @Test
    fun pendingRequestsAreBoundedAndCentralBrowserSessionIsReused() {
        val previous = "b".repeat(64)
        val started = start(browserCookie = Cookie(BrowserCookies.NAME, previous))
        assertEquals(302, complete(started).response.status)
        verify(sessions).browserLogin(anyString(), anyString(), anyString(), anyString(), eq(previous))
        var session: MockHttpSession? = null
        repeat(8) { session = start(existing = session).session }
        mvc.get(OidcProperties.START_PATH) { this.session = session }.andExpect { status { isTooManyRequests() } }
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun oidcProperties(registry: DynamicPropertyRegistry) {
            registry.add("auth.oidc.enabled") { "true" }
            registry.add("auth.oidc.issuer-uri") { TestOidc.ISSUER }
            registry.add("auth.oidc.client-id") { TestOidc.CLIENT_ID }
            registry.add("auth.oidc.client-secret") { "synthetic-client-secret" }
            registry.add("auth.oidc.redirect-uri") { TestOidc.REDIRECT }
        }
    }
}
