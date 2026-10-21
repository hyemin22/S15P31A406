package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.session.service.BrowserLoginGrant
import kr.co.gscode.auth.session.service.RefreshGrant
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.nullable
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.saml2.provider.service.web.HttpSessionSaml2AuthenticationRequestRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import kotlin.test.assertNotNull

// DB·Redis를 대체하되 실제 SAML 서명 검증과 SecurityFilterChain을 실행합니다.
@SpringBootTest(properties = ["server.ssl.enabled=false", "spring.sql.init.mode=never", "auth.access-cache.maintenance-enabled=false"])
@ActiveProfiles("local")
@AutoConfigureMockMvc
class SamlBrowserFlowTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var requests: HttpSessionSaml2AuthenticationRequestRepository

    @MockitoBean lateinit var sessions: SessionService

    @MockitoBean lateinit var access: AppAccessService

    @MockitoBean lateinit var flows: AppLoginFlowRepository

    @MockitoBean lateinit var jdbc: JdbcTemplate

    @MockitoBean lateinit var dataSource: javax.sql.DataSource

    @MockitoBean lateinit var redis: StringRedisTemplate

    private data class Started(
        val session: MockHttpSession,
        val id: String,
        val relay: String,
    )

    private fun start(
        state: String,
        existing: MockHttpSession? = null,
        browserCookie: jakarta.servlet.http.Cookie? = null,
    ): Started {
        given(flows.find(state)).willReturn(AppLoginFlow("sales.dev.gscode.co.kr", "/dashboard"))
        val result =
            mvc
                .get("/saml2/authenticate/azure?appState=" + state) {
                    if (existing != null) session = existing
                    if (browserCookie != null) cookie(browserCookie)
                }.andExpect { status { isFound() } }
                .andReturn()
        val query =
            URI(assertNotNull(result.response.redirectedUrl)).rawQuery.split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8)
            }
        val relay = assertNotNull(query["RelayState"])
        result.request.setParameter("RelayState", relay)
        return Started(
            result.request.session as MockHttpSession,
            assertNotNull(requests.loadAuthenticationRequest(result.request)?.id),
            relay,
        )
    }

    private fun grant() {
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
    fun twoTabsCompleteSignedSamlResponsesInReverseOrderAndReturnToTheirOwnFlow() {
        grant()
        val first = start("1".repeat(64))
        val second = start("2".repeat(64), first.session)
        for ((started, state) in listOf(second to "2".repeat(64), first to "1".repeat(64))) {
            val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=" + state + "&code=synthetic"
            given(access.login(state, "a".repeat(64))).willReturn(target)
            mvc
                .post("/api/v1/auth/sso/acs") {
                    session = started.session
                    contentType = MediaType.APPLICATION_FORM_URLENCODED
                    param("RelayState", started.relay)
                    param("SAMLResponse", TestIdp.response(started.id))
                }.andExpect {
                    status { isFound() }
                    redirectedUrl(target)
                }
        }
        mvc
            .post("/api/v1/auth/sso/acs") {
                session = first.session
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("RelayState", first.relay)
                param("SAMLResponse", TestIdp.response(first.id))
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun failedSamlResponseInOneTabDoesNotDeleteOtherTabsRequest() {
        grant()
        val first = start("3".repeat(64))
        val second = start("4".repeat(64), first.session)
        mvc
            .post("/api/v1/auth/sso/acs") {
                session = first.session
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("RelayState", first.relay)
                param("SAMLResponse", TestIdp.response(first.id, signed = false))
            }.andExpect { status { isUnauthorized() } }
        val target = "https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=second"
        given(access.login("4".repeat(64), "a".repeat(64))).willReturn(target)
        mvc
            .post("/api/v1/auth/sso/acs") {
                session = second.session
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("RelayState", second.relay)
                param("SAMLResponse", TestIdp.response(second.id))
            }.andExpect {
                status { isFound() }
                redirectedUrl(target)
            }
    }

    @Test
    fun simultaneousReplayOfSameSignedResponseHasExactlyOneWinner() {
        grant()
        val started = start("5".repeat(64))
        given(access.login("5".repeat(64), "a".repeat(64))).willReturn("https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=once")
        val signed = TestIdp.response(started.id)
        val barrier = java.util.concurrent.CyclicBarrier(2)
        val statuses =
            java.util.concurrent.Executors.newFixedThreadPool(2).use { pool ->
                (1..2)
                    .map {
                        pool.submit(
                            java.util.concurrent.Callable {
                                barrier.await()
                                mvc
                                    .post("/api/v1/auth/sso/acs") {
                                        session = started.session
                                        contentType = MediaType.APPLICATION_FORM_URLENCODED
                                        param("RelayState", started.relay)
                                        param("SAMLResponse", signed)
                                    }.andReturn()
                                    .response.status
                            },
                        )
                    }.map { it.get() }
                    .sorted()
            }
        kotlin.test.assertEquals(listOf(302, 401), statuses)
    }

    @Test
    fun tooManyConcurrentSamlStartsReturn429InsteadOfOverwritingOtherTabs() {
        var session: MockHttpSession? = null
        for (index in 1..8) session = start(index.toString().padStart(64, '0'), session).session
        mvc.get("/saml2/authenticate/azure") { this.session = session }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun centralBrowserCookieIsRememberedBeforeCrossSiteSamlPost() {
        grant()
        val previous = "b".repeat(64)
        val started =
            start(
                "6".repeat(64),
                browserCookie = jakarta.servlet.http.Cookie(kr.co.gscode.auth.appaccess.controller.BrowserCookies.NAME, previous),
            )
        given(
            access.login("6".repeat(64), "a".repeat(64)),
        ).willReturn("https://sales.dev.gscode.co.kr/_gscode/auth/callback?state=existing")
        mvc
            .post("/api/v1/auth/sso/acs") {
                session = started.session
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("RelayState", started.relay)
                param("SAMLResponse", TestIdp.response(started.id))
            }.andExpect { status { isFound() } }
        org.mockito.Mockito
            .verify(
                sessions,
            ).browserLogin(anyString(), anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq(previous))
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun samlProperties(registry: DynamicPropertyRegistry) {
            registry.add("auth.saml.enabled") { "true" }
            registry.add("auth.saml.metadata-location") { TestIdp.metadata.toUri().toString() }
            registry.add("auth.saml.entity-id") { "test-sp" }
            registry.add("auth.saml.acs-url") { "https://localhost/api/v1/auth/sso/acs" }
            registry.add("auth.saml.subject-attribute") { "subject" }
            registry.add("auth.saml.name-attribute") { "displayName" }
            registry.add("auth.saml.email-attribute") { "email" }
            registry.add("auth.saml.employee-number-attribute") { "employeeNo" }
        }
    }
}
