package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.oidc.ConcurrentOidcRequestRepository
import kr.co.gscode.auth.oidc.IdentityProvider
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
        "auth.app-access.enabled=true",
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
        val provider: IdentityProvider,
    )

    @BeforeEach
    fun configure() {
        given(registrations.findByRegistrationId("entra-dev")).willReturn(TestOidc.registration())
        given(registrations.findByRegistrationId("entra-corp")).willReturn(TestOidc.registration(corp = true))
        given(sessions.browserLogin(anyString(), anyString(), anyString(), nullable(String::class.java), anyString(), anyString()))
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
        provider: IdentityProvider = IdentityProvider.DEV,
    ): Started {
        appState?.let { given(flows.find(it)).willReturn(AppLoginFlow("sales.dev.gscode.co.kr", "/dashboard")) }
        val result =
            mvc
                .get(provider.startPath) {
                    if (appState != null) param("appState", appState)
                    if (existing != null) session = existing
                    if (browserCookie != null) cookie(browserCookie)
                }.andReturn()
        assertEquals(302, result.response.status)
        val query = TestOidc.query(URI(assertNotNull(result.response.redirectedUrl)).rawQuery)
        result.request.setParameter("state", assertNotNull(query["state"]))
        return Started(
            result.request.session as MockHttpSession,
            assertNotNull(requests.loadAuthorizationRequest(result.request)),
            provider,
        )
    }

    private fun complete(
        started: Started,
        variant: TestOidc.Variant = TestOidc.Variant(),
        code: String? = null,
        state: String? = null,
    ): MvcResult =
        mvc
            .perform(
                requestGet(started.provider.callbackPath)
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
    fun loginScreenListsBothTenantsAndEachStartsItsOwnRegistration() {
        mvc.get("/api/v1/auth/sso/providers").andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.data[0]") { value("CORP") }
            jsonPath("$.data[1]") { value("DEV") }
        }
        // 둘 다 켜져 있으면 고를 수 있는 포털 로그인 화면으로, 고른 뒤에는 그 등록 정보로 보냅니다.
        mvc.get("/api/v1/auth/sso/login").andExpect { redirectedUrl("https://gscode.localhost:5173/login") }
        given(flows.find("5".repeat(64))).willReturn(AppLoginFlow("sales.dev.gscode.co.kr", "/dashboard"))
        mvc.get("/api/v1/auth/sso/login?appState=" + "5".repeat(64)).andExpect {
            redirectedUrl("https://gscode.localhost:5173/login?appState=" + "5".repeat(64))
        }
        mvc.get("/api/v1/auth/sso/login?provider=CORP").andExpect { redirectedUrl("/oauth2/authorization/entra-corp") }
        mvc.get("/api/v1/auth/sso/login?provider=DEV&appState=" + "5".repeat(64)).andExpect {
            redirectedUrl("/oauth2/authorization/entra-dev?appState=" + "5".repeat(64))
        }
        mvc.get("/api/v1/auth/sso/login?provider=entra-dev").andExpect { status { isBadRequest() } }
        val corp = start(provider = IdentityProvider.CORP)
        assertEquals(TestOidc.CORP_CLIENT_ID, corp.authorization.clientId)
        assertEquals("https://localhost/login/oauth2/code/entra-corp", corp.authorization.redirectUri)
        assertEquals("https://localhost/login/oauth2/code/entra-dev", start().authorization.redirectUri)
    }

    @Test
    fun loginStartsOidcWithPkceNonceAndAccountReconfirmation() {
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
            "${TestOidc.TENANT}:${TestOidc.OID}",
            "Synthetic User",
            "synthetic@example.invalid",
            null,
            "TEST-001",
            "SSAFY 프로젝트",
        )
        assertEquals("no-store", result.response.getHeader("Cache-Control"))
        assertNull(result.request.session.getAttribute("SPRING_SECURITY_CONTEXT"))
    }

    @Test
    fun newlyRegisteredMemberReturnsToThePortalWithAnOnboardingHint() {
        given(sessions.browserLogin(anyString(), anyString(), anyString(), nullable(String::class.java), anyString(), anyString()))
            .willReturn(BrowserLoginGrant("a".repeat(64), Instant.now().plusSeconds(300), newMemberId = 41))
        val result = complete(start())
        assertEquals(302, result.response.status)
        assertEquals("https://gscode.localhost:5173/auth/callback?newMember=41", result.response.redirectedUrl)
    }

    @Test
    fun newMemberHintDoesNotReplaceAnAppLoginReturnPath() {
        given(sessions.browserLogin(anyString(), anyString(), anyString(), nullable(String::class.java), anyString(), anyString()))
            .willReturn(BrowserLoginGrant("a".repeat(64), Instant.now().plusSeconds(300), newMemberId = 41))
        val state = "6".repeat(64)
        val target = "https://app.example.invalid/_gscode/auth/callback?state=synthetic"
        given(access.login(state, "a".repeat(64))).willReturn(target)
        assertEquals(target, complete(start(state)).response.redirectedUrl)
    }

    @Test
    fun localHttpCallbackCanRelayToHttpsAndCreateTheExistingPlatformSession() {
        given(registrations.findByRegistrationId("entra-corp")).willReturn(
            org.springframework.security.oauth2.client.registration.ClientRegistration
                .withClientRegistration(TestOidc.registration(corp = true))
                .redirectUri("http://localhost:3000/auth/callback")
                .build(),
        )
        val started = start(provider = IdentityProvider.CORP)
        assertEquals("http://localhost:3000/auth/callback", started.authorization.redirectUri)
        val code = TestOidc.code(started.authorization)
        // 중계 서버의 302 이후 브라우저가 원래 HTTPS 호스트의 HttpOnly 세션 쿠키와 함께 요청합니다.
        val result = complete(started, code = code)
        assertEquals(302, result.response.status)
        assertEquals("https://gscode.localhost:5173/auth/callback", result.response.redirectedUrl)
        assertTrue(result.response.getHeaders("Set-Cookie").any { it.contains("Secure") && it.contains("HttpOnly") })
        verify(sessions).browserLogin(
            "${TestOidc.CORP_TENANT}:${TestOidc.OID}",
            "Synthetic User",
            "synthetic@example.invalid",
            null,
            "TEST-001",
            "SSAFY 프로젝트",
        )
        assertEquals(401, complete(started, code = code).response.status)
    }

    @Test
    fun sameObjectIdInCorpTenantIsADifferentMember() {
        assertEquals(302, complete(start(provider = IdentityProvider.CORP)).response.status)
        verify(sessions).browserLogin(
            "${TestOidc.CORP_TENANT}:${TestOidc.OID}",
            "Synthetic User",
            "synthetic@example.invalid",
            null,
            "TEST-001",
            "SSAFY 프로젝트",
        )
    }

    @Test
    fun tokenFromTheOtherTenantIsRejected() {
        val variants =
            listOf(
                IdentityProvider.CORP to TestOidc.Variant(issuer = TestOidc.ISSUER, tenant = TestOidc.TENANT),
                IdentityProvider.CORP to TestOidc.Variant(tenant = TestOidc.TENANT),
                IdentityProvider.CORP to TestOidc.Variant(audience = TestOidc.CLIENT_ID),
                IdentityProvider.DEV to TestOidc.Variant(issuer = TestOidc.CORP_ISSUER, tenant = TestOidc.CORP_TENANT),
                IdentityProvider.DEV to TestOidc.Variant(tenant = TestOidc.CORP_TENANT),
            )
        for ((provider, variant) in variants) {
            val result = complete(start(provider = provider), variant)
            assertEquals(401, result.response.status, "$provider $variant")
            assertTrue(result.response.getHeaders("Set-Cookie").isEmpty())
        }
        verifyNoInteractions(sessions)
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
                TestOidc.Variant(displayName = "Synthetic User"),
                TestOidc.Variant(displayName = "Synthetic User()/SSAFY 프로젝트"),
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
        verify(sessions).browserLogin(anyString(), anyString(), anyString(), eq(previous), eq("TEST-001"), eq("SSAFY 프로젝트"))
        var session: MockHttpSession? = null
        repeat(8) { session = start(existing = session).session }
        mvc.get(IdentityProvider.DEV.startPath) { this.session = session }.andExpect { status { isTooManyRequests() } }
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun oidcProperties(registry: DynamicPropertyRegistry) {
            registry.add("auth.oidc.redirect-base-url") { TestOidc.BASE_URL }
            registry.add("auth.oidc.dev.issuer-uri") { TestOidc.ISSUER }
            registry.add("auth.oidc.dev.client-id") { TestOidc.CLIENT_ID }
            registry.add("auth.oidc.dev.client-secret") { TestOidc.SECRET }
            registry.add("auth.oidc.corp.issuer-uri") { TestOidc.CORP_ISSUER }
            registry.add("auth.oidc.corp.client-id") { TestOidc.CORP_CLIENT_ID }
            registry.add("auth.oidc.corp.client-secret") { TestOidc.SECRET }
        }
    }
}
