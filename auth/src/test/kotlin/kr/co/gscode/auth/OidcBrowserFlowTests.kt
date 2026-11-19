package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.loginstate.LoginStateCodec
import kr.co.gscode.auth.loginstate.LoginStateProperties
import kr.co.gscode.auth.loginstate.LoginStateType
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
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.GenericContainer
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get as requestGet

// 외부 저장소는 대체하되 코드 교환·PKCE·서명·OIDC 검증은 실제 SecurityFilterChain과 합성 HTTP 서버로 실행합니다.
// 로그인 진행 정보는 JWE 쿠키로만 오가며(ADR 0060), 요청마다 HttpSession이 생기지 않는지 함께 확인합니다.
@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=never",
        "auth.access-cache.maintenance-enabled=false",
        "auth.mcp.enabled=true",
        "auth.mcp.cleanup-initial-delay=PT24H",
        "auth.app-access.enabled=true",
        "auth.login-state.key=" + OidcBrowserFlowTests.LOGIN_STATE_KEY,
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(OidcBrowserFlowTests.RedisOnly::class)
class OidcBrowserFlowTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var requests: ConcurrentOidcRequestRepository

    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @MockitoBean lateinit var sessions: SessionService

    @MockitoBean lateinit var access: AppAccessService

    @MockitoBean lateinit var flows: AppLoginFlowRepository

    @MockitoBean lateinit var jdbc: JdbcTemplate

    @MockitoBean lateinit var dataSource: javax.sql.DataSource

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var registrationRepository: ClientRegistrationRepository

    @Autowired lateinit var logins: kr.co.gscode.auth.oidc.OidcBrowserLogins

    /** 브라우저 쿠키 저장소. 응답의 Set-Cookie를 반영하고(Max-Age=0이면 지움) 다음 요청에 보냅니다. */
    private class Browser {
        val cookies = linkedMapOf<String, String>()

        fun apply(response: MockHttpServletResponse) =
            synchronized(this) {
                response.cookies.forEach { if (it.maxAge == 0) cookies.remove(it.name) else cookies[it.name] = it.value }
            }

        fun snapshot(): Array<Cookie> = synchronized(this) { cookies.map { (name, value) -> Cookie(name, value) }.toTypedArray() }
    }

    private data class Started(
        val browser: Browser,
        val state: String,
        val cookie: Cookie,
        val authorization: OAuth2AuthorizationRequest,
        val provider: IdentityProvider,
        val query: Map<String, String>,
    )

    // 앱 로그인 state를 연 값(흐름 ID·앱 호스트·만료). 로그인 진행 쿠키에는 이 값만 담겨 콜백에서 그대로 돌아옵니다.
    private val flowExpiry = Instant.now().plusSeconds(600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)

    private fun flowFor(appState: String) = AppLoginFlow(appState.take(43), "sales.dev.gscode.co.kr", flowExpiry)

    @TestConfiguration(proxyBeanMethods = false)
    class RedisOnly {
        @Bean
        @ServiceConnection(name = "redis")
        fun redisContainer() = GenericContainer("redis:7.4-alpine").withExposedPorts(6379)
    }

    @BeforeEach
    fun configure() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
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
        browser: Browser = Browser(),
        browserCookie: Cookie? = null,
        provider: IdentityProvider = IdentityProvider.DEV,
    ): Started {
        appState?.let { given(flows.find(it)).willReturn(flowFor(it)) }
        browserCookie?.let { browser.cookies[it.name] = it.value }
        val sent = browser.snapshot()
        val result =
            mvc
                .get(provider.startPath) {
                    if (appState != null) param("appState", appState)
                    if (sent.isNotEmpty()) cookie(*sent)
                }.andReturn()
        assertEquals(302, result.response.status)
        assertNull(result.request.getSession(false), "로그인 시작은 HttpSession을 만들지 않습니다")
        browser.apply(result.response)
        val query = TestOidc.query(URI(assertNotNull(result.response.redirectedUrl)).rawQuery)
        val state = assertNotNull(query["state"])
        val name = ConcurrentOidcRequestRepository.COOKIE_PREFIX + state
        val cookie = Cookie(name, assertNotNull(browser.cookies[name]))
        // 콜백이 받을 요청과 같은 모양(state 파라미터 + 쿠키)으로 저장소가 다시 만든 인가 요청을 읽습니다.
        val callback =
            MockHttpServletRequest("GET", provider.callbackPath).apply {
                setParameter("state", state)
                setCookies(cookie)
            }
        return Started(browser, state, cookie, assertNotNull(requests.loadAuthorizationRequest(callback)), provider, query)
    }

    private fun complete(
        started: Started,
        variant: TestOidc.Variant = TestOidc.Variant(),
        code: String? = null,
        state: String? = null,
        cookies: Array<Cookie> = started.browser.snapshot(),
    ): MvcResult {
        val request =
            requestGet(started.provider.callbackPath)
                .secure(true)
                .with {
                    it.apply {
                        scheme = "https"
                        serverPort = 443
                    }
                }.param("state", state ?: started.state)
                .param("code", code ?: TestOidc.code(started.authorization, variant))
        if (cookies.isNotEmpty()) request.cookie(*cookies)
        val result = mvc.perform(request).andReturn()
        assertNull(result.request.getSession(false), "콜백은 HttpSession을 만들지 않습니다")
        started.browser.apply(result.response)
        return result
    }

    /** 실패 응답은 로그인 쿠키(리프레시·브라우저)를 만들지 않고, 받은 로그인 진행 쿠키를 지우는 것만 허용합니다. */
    private fun assertNoLoginCookies(result: MvcResult) {
        result.response.getHeaders("Set-Cookie").forEach {
            assertTrue(it.startsWith(ConcurrentOidcRequestRepository.COOKIE_PREFIX) && it.contains("Max-Age=0"), it)
        }
    }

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
        given(flows.find("5".repeat(64))).willReturn(flowFor("5".repeat(64)))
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
        // Entra로 보내는 주소의 값입니다. state·PKCE 검증값·nonce는 32바이트 난수(base64url 43자)입니다.
        assertEquals("code", started.query["response_type"])
        assertEquals("S256", started.query["code_challenge_method"])
        assertEquals("query", started.query["response_mode"])
        assertEquals("login", started.query["prompt"])
        assertEquals(43, started.state.length)
        val verifier = assertNotNull(started.authorization.getAttribute<String>("code_verifier"))
        val nonce = assertNotNull(started.authorization.getAttribute<String>("nonce"))
        assertEquals(43, verifier.length)
        assertEquals(LoginStateCodec.s256(verifier), started.query["code_challenge"])
        assertEquals(LoginStateCodec.s256(nonce), started.query["nonce"])
        // 검증값·nonce 원문은 주소에도 쿠키 원문에도 드러나지 않습니다.
        assertFalse(started.query.values.any { it == verifier || it == nonce })
        assertFalse(started.cookie.value.contains(verifier))
        assertEquals("__Host-gscode_oidc_" + started.state, started.cookie.name)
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
        // 성공하면 그 탭의 로그인 진행 쿠키를 지웁니다.
        assertTrue(
            result.response.getHeaders("Set-Cookie").any {
                it.startsWith(ConcurrentOidcRequestRepository.COOKIE_PREFIX) && it.contains("Max-Age=0")
            },
        )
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
        given(access.login(flowFor(state), "a".repeat(64))).willReturn(target)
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
        // 중계 서버의 302 이후 브라우저가 원래 HTTPS 호스트의 HttpOnly 로그인 진행 쿠키와 함께 요청합니다.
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
        assertEquals(401, complete(started, code = code, cookies = arrayOf(started.cookie)).response.status)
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
            assertNoLoginCookies(result)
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
            assertNoLoginCookies(result)
        }
        verifyNoInteractions(sessions)
    }

    @Test
    fun wrongStateUnsolicitedResponseAndReplayAreRejected() {
        val started = start()
        val code = TestOidc.code(started.authorization)
        assertEquals(401, complete(started, code = code, state = "wrong-state").response.status)
        assertEquals(401, complete(started, code = code, state = LoginStateCodec.randomToken()).response.status)
        assertEquals(302, complete(started, code = code).response.status)
        assertFalse(started.browser.cookies.containsKey(started.cookie.name), "성공한 콜백은 그 탭의 쿠키를 지웁니다")
        assertEquals(401, complete(started, code = code).response.status)
        // 지운 쿠키를 다시 보내고 새 코드를 받아도 같은 로그인 진행 정보로는 한 번만 성공합니다.
        assertEquals(401, complete(started, cookies = arrayOf(started.cookie)).response.status)
        val unsolicited = mvc.get("${TestOidc.CALLBACK_PATH}?state=unsolicited&code=unknown").andReturn()
        assertEquals(401, unsolicited.response.status)
    }

    @Test
    fun forgedExpiredAndSwappedLoginStateCookiesAreRejected() {
        val started = start()
        val value = started.cookie.value
        // 암호문 한 글자만 바꿔도 복호화(인증 태그 확인)에 실패합니다.
        val parts = value.split('.').toMutableList()
        parts[3] = parts[3].replaceRange(0, 1, if (parts[3][0] == 'A') "B" else "A")
        assertEquals(401, complete(started, cookies = arrayOf(Cookie(started.cookie.name, parts.joinToString(".")))).response.status)
        // 다른 키로 만든 값(다른 환경·위조)은 열지 않습니다.
        val otherKey = LoginStateCodec(LoginStateProperties(Base64.getEncoder().encodeToString(ByteArray(32) { 9 })), Clock.systemUTC())
        val forged =
            otherKey.seal(
                LoginStateType.OIDC_REQUEST,
                mapOf("st" to started.state, "rid" to "entra-dev", "cv" to "forged-verifier", "n" to "forged-nonce"),
                Duration.ofMinutes(10),
            )
        assertEquals(401, complete(started, cookies = arrayOf(Cookie(started.cookie.name, forged))).response.status)
        // 같은 키라도 10분이 지난 값은 받지 않습니다.
        val past = Clock.fixed(Instant.now().minus(Duration.ofMinutes(11)), ZoneOffset.UTC)
        val expired =
            LoginStateCodec(LoginStateProperties(LOGIN_STATE_KEY), past).seal(
                LoginStateType.OIDC_REQUEST,
                mapOf(
                    "st" to started.state,
                    "rid" to "entra-dev",
                    "cv" to assertNotNull(started.authorization.getAttribute<String>("code_verifier")),
                    "n" to assertNotNull(started.authorization.getAttribute<String>("nonce")),
                ),
                Duration.ofMinutes(10),
            )
        assertEquals(401, complete(started, cookies = arrayOf(Cookie(started.cookie.name, expired))).response.status)
        // 다른 탭의 쿠키 값을 이 탭의 이름으로 바꿔 보내도 JWE 안의 state가 달라 거절합니다.
        val other = start(browser = started.browser)
        assertEquals(401, complete(started, cookies = arrayOf(Cookie(started.cookie.name, other.cookie.value))).response.status)
        // 같은 이름의 쿠키가 둘이면 어느 것도 믿지 않습니다.
        assertEquals(401, complete(started, cookies = arrayOf(started.cookie, started.cookie)).response.status)
        verifyNoInteractions(sessions)
        // 원래 쿠키는 그대로 성공합니다.
        assertEquals(302, complete(started, cookies = arrayOf(started.cookie)).response.status)
    }

    @Test
    fun anotherInstanceWithTheSameKeyCompletesTheLoginWithoutSharedMemory() {
        val started = start("7".repeat(64))
        val callback =
            MockHttpServletRequest("GET", started.provider.callbackPath).apply {
                setParameter("state", started.state)
                setCookies(started.cookie)
            }

        // 시작을 받은 pod와 메모리를 나누지 않는 다른 인스턴스(콜백을 받은 pod)입니다. 같은 키와 등록 정보만 있습니다.
        fun instance(properties: LoginStateProperties) =
            ConcurrentOidcRequestRepository(
                flows,
                registrationRepository,
                LoginStateCodec(properties, Clock.systemUTC()),
                Clock.systemUTC(),
            )
        val podB = instance(LoginStateProperties(LOGIN_STATE_KEY))
        val response = MockHttpServletResponse()
        val restored = assertNotNull(podB.removeAuthorizationRequest(callback, response))
        assertEquals(started.authorization.state, restored.state)
        assertEquals(started.authorization.redirectUri, restored.redirectUri)
        assertEquals(started.authorization.additionalParameters, restored.additionalParameters)
        assertEquals(started.authorization.attributes, restored.attributes)
        assertEquals(flowFor("7".repeat(64)), callback.getAttribute(ConcurrentOidcRequestRepository.APP_FLOW))
        assertTrue(assertNotNull(response.getHeader("Set-Cookie")).contains("Max-Age=0"))
        // 키를 바꾼 직후 이전 키를 previous-key로 둔 pod도 엽니다. 키가 다른 pod는 열지 못합니다.
        val rotated = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        assertNotNull(instance(LoginStateProperties(rotated, LOGIN_STATE_KEY)).loadAuthorizationRequest(callback))
        assertNull(instance(LoginStateProperties(rotated)).loadAuthorizationRequest(callback))
        // 시작한 요청의 메모리를 쓰지 않으므로 쿠키만 받은 콜백도 성공합니다.
        val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=pod-b"
        given(access.login(flowFor("7".repeat(64)), "a".repeat(64))).willReturn(target)
        assertEquals(target, complete(started).response.redirectedUrl)
    }

    @Test
    fun noHttpSessionIsCreatedEvenForOtherMethods() {
        val post = mvc.post(IdentityProvider.DEV.startPath).andReturn()
        assertNull(post.request.getSession(false))
        val callback = mvc.post(IdentityProvider.DEV.callbackPath + "?state=" + LoginStateCodec.randomToken() + "&code=c").andReturn()
        assertEquals(401, callback.response.status)
        assertNull(callback.request.getSession(false))
        assertTrue(callback.response.getHeaders("Set-Cookie").none { it.startsWith("JSESSIONID") })
    }

    @Test
    fun twoTabsCompleteInReverseOrderAndReturnToTheirOwnApp() {
        val first = start("1".repeat(64))
        val second = start("2".repeat(64), first.browser)
        for ((started, state) in listOf(second to "2".repeat(64), first to "1".repeat(64))) {
            val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=$state&code=synthetic"
            given(access.login(flowFor(state), "a".repeat(64))).willReturn(target)
            val result = complete(started)
            assertEquals(302, result.response.status)
            assertEquals(target, result.response.redirectedUrl)
        }
    }

    @Test
    fun failedLoginConsumesOnlyThatTabsRequest() {
        val first = start("3".repeat(64))
        val second = start("4".repeat(64), first.browser)
        assertEquals(401, complete(first, TestOidc.Variant(wrongNonce = true)).response.status)
        assertFalse(first.browser.cookies.containsKey(first.cookie.name))
        assertTrue(first.browser.cookies.containsKey(second.cookie.name))
        val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=second"
        given(access.login(flowFor("4".repeat(64)), "a".repeat(64))).willReturn(target)
        assertEquals(target, complete(second).response.redirectedUrl)
        assertEquals(401, complete(first).response.status)
    }

    @Test
    fun simultaneousReplayHasExactlyOneWinner() {
        val started = start()
        val code = TestOidc.code(started.authorization)
        val cookies = started.browser.snapshot()
        val barrier = CyclicBarrier(2)
        val statuses =
            Executors.newFixedThreadPool(2).use { pool ->
                (1..2)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await()
                                complete(started, code = code, cookies = cookies).response.status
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
        val browser = Browser()
        repeat(ConcurrentOidcRequestRepository.MAX_PENDING) { start(browser = browser) }
        val sent = browser.snapshot()
        mvc.get(IdentityProvider.DEV.startPath) { cookie(*sent) }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun tabsOfTheSameBrowserShareTheBrowserTokenThroughRedisAndOtherBrowsersDoNot() {
        // 첫 로그인이 만든 브라우저 토큰을, 쿠키가 아직 반영되지 않은 같은 브라우저의 다른 탭 로그인이 그대로 씁니다.
        val created = "c".repeat(64)
        given(sessions.browserLogin(anyString(), anyString(), anyString(), nullable(String::class.java), anyString(), anyString()))
            .willReturn(
                BrowserLoginGrant(
                    created,
                    Instant.now().plusSeconds(300),
                    RefreshGrant("synthetic-refresh", Instant.now().plusSeconds(300), created),
                ),
            )
        val first = start()
        val second = start(browser = first.browser)
        val secondCookies = second.browser.snapshot()
        assertEquals(302, complete(first).response.status)
        assertEquals(302, complete(second, cookies = secondCookies).response.status)
        verify(sessions).browserLogin(anyString(), anyString(), anyString(), eq(null), anyString(), anyString())
        verify(sessions).browserLogin(anyString(), anyString(), anyString(), eq(created), anyString(), anyString())
        // Redis에는 토큰 원문을 두지 않습니다.
        val keys = redis.keys("auth:oidc-browser:*")
        assertEquals(1, keys.size)
        assertFalse(assertNotNull(redis.opsForValue().get(keys.single())).contains(created))
        // 브라우저 식별 쿠키가 다른 브라우저는 따로 로그인합니다.
        assertEquals(302, complete(start()).response.status)
        verify(sessions, times(2)).browserLogin(anyString(), anyString(), anyString(), eq(null), anyString(), anyString())
    }

    @Test
    fun simultaneousCallbacksOfOneBrowserWaitForTheLockAndShareOneBrowserToken() {
        val browserId = LoginStateCodec.randomToken()
        val created =
            java.util.concurrent.atomic
                .AtomicInteger()
        val barrier = CyclicBarrier(3)
        val tokens =
            Executors.newFixedThreadPool(3).use { pool ->
                (1..3)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await()
                                logins
                                    .login(browserId, null) { existing ->
                                        // 잠금 안에서는 한 번에 하나만 실행합니다. 느린 DB 처리를 흉내 냅니다.
                                        Thread.sleep(200)
                                        existing?.let { BrowserLoginGrant(it, Instant.now().plusSeconds(300)) }
                                            ?: BrowserLoginGrant(
                                                "%064d".format(created.incrementAndGet()),
                                                Instant.now().plusSeconds(300),
                                            )
                                    }.browserToken
                            },
                        )
                    }.map { it.get() }
            }
        assertEquals(1, created.get())
        assertEquals(1, tokens.toSet().size)
        assertTrue(redis.keys("auth:oidc-browser-lock:*").isEmpty(), "잠금은 끝나면 풀립니다")
    }

    @Test
    fun loginStateCookiesFitTheDefaultRequestHeaderLimit() {
        // Entra 콜백 요청에 붙는 쿠키: 로그인 진행 쿠키(최대 개수, 앱 복귀 state 포함), 브라우저 식별·중앙 브라우저 쿠키.
        // 리프레시 쿠키는 SameSite=Strict라 Entra에서 돌아오는 요청에는 붙지 않습니다.
        val browser = Browser()
        repeat(ConcurrentOidcRequestRepository.MAX_PENDING) { start("8".repeat(64), browser) }
        browser.cookies[BrowserCookies.NAME] = "b".repeat(64)
        val cookieHeader = browser.cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" }
        val single =
            browser.cookies
                .filterKeys { it.startsWith(ConcurrentOidcRequestRepository.COOKIE_PREFIX) }
                .values
                .maxOf { it.length }
        // Entra 인가 코드는 1KB를 넘을 수 있어 2KB로 잡고, 브라우저 기본 헤더는 1.5KB로 잡습니다(추정).
        val requestLine =
            "GET /login/oauth2/code/entra-corp?code=" + "x".repeat(2048) + "&state=" + "s".repeat(43) +
                "&session_state=" + "s".repeat(36) + " HTTP/1.1"
        val total = requestLine.length + "Cookie: ".length + cookieHeader.length + 1536
        println("로그인 진행 쿠키 1개 값 ${single}B, 쿠키 헤더 ${cookieHeader.length}B, 콜백 요청 헤더 추정 ${total}B")
        assertTrue(single <= 700, "쿠키 하나 $single")
        assertTrue(total < 8192, "Tomcat 요청 헤더 기본 한도(8KB)를 넘습니다: $total")
    }

    companion object {
        // 테스트용 합성 키: 바이트 0~31을 차례로 base64로 쓴 값입니다(.gitleaks.toml 예외). 실제 환경 키가 아닙니다.
        const val LOGIN_STATE_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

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
