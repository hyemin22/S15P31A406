package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.config.AppServiceTokenProperties
import kr.co.gscode.auth.appaccess.controller.AppAccessController
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.AppErrorPage
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppAccessRepository
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.appaccess.service.AppAccessPolicy
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.appaccess.service.AppDailyAccessRecorder
import kr.co.gscode.auth.instrumentation.AppInstrumentationTokens
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.net.URI
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class AppServiceTokenTests {
    private val healthToken = InstrumentationTestTokens.health
    private val prometheusToken = InstrumentationTestTokens.prometheus
    private val properties = AppAccessProperties(serviceTokens = AppServiceTokenProperties(healthToken, prometheusToken))
    private val cache = mock(AccessCacheService::class.java)
    private val browsers = mock(BrowserSessionRepository::class.java)
    private val sessions = mock(SessionService::class.java)
    private val flows = mock(AppLoginFlowRepository::class.java)
    private val hosts = listOf("sales.dev.gscode.co.kr", "sales.gscode.co.kr")
    private val endpoints = listOf("/actuator/health" to healthToken, "/actuator/prometheus" to prometheusToken)
    private val app = AppAccess(101, 7, "OPERATING", "dev-image", "public-image")
    private val records = mock(AppDailyAccessRecorder::class.java)
    private val check = "/internal/v1/app-access/check"

    private fun mvc(configuration: AppAccessProperties = properties): MockMvc {
        val policy = AppAccessPolicy(configuration)
        val instrumentation =
            AppInstrumentationTokens(
                InstrumentationTestTokens.key,
                InstrumentationTestTokens.jwtProperties,
                Clock.systemUTC(),
                configuration,
            )
        val access =
            AppAccessService(
                policy,
                cache,
                browsers,
                sessions,
                configuration,
                flows,
                instrumentation,
                mock(AppAccessRepository::class.java),
            )
        return MockMvcBuilders
            .standaloneSetup(AppAccessController(access, policy, flows, BrowserCookies(Clock.systemUTC()), configuration, records))
            .setControllerAdvice(
                AppAccessErrors(
                    AppErrorPage(AuthProperties(listOf("https://portal.example.invalid"), "https://portal.example.invalid/callback")),
                ),
            ).build()
    }

    @BeforeEach
    fun prepare() {
        given(cache.app("sales")).willReturn(app)
    }

    @Test
    fun callerTokensAuthorizeOnlyTheirEndpointOnBothHostsAndStripCredentialsAndSpoofedIdentity() {
        val mvc = mvc()
        for (host in hosts) {
            for ((path, token) in endpoints) {
                val response =
                    mvc
                        .perform(
                            request(HttpMethod.GET, check + path)
                                .header("Host", host)
                                .header("Authorization", "Bearer " + token)
                                .header("Sec-Fetch-Mode", "navigate")
                                .header("Sec-Fetch-Dest", "document")
                                .header("X-GSCode-Member-Id", "999")
                                .cookie(
                                    Cookie("__Host-gscode_refresh", "synthetic-refresh"),
                                    Cookie("__Host-gscode_flow_test", "synthetic-flow"),
                                    Cookie("gscode_refresh", "synthetic-legacy-refresh"),
                                    Cookie("preference", "dark"),
                                ),
                        ).andExpect(status().isOk)
                        .andReturn()
                        .response
                assertEquals("", response.getHeader("Authorization"))
                assertEquals("preference=dark", response.getHeader("Cookie"))
                assertEquals("", response.getHeader("X-GSCode-Member-Id"))
            }
        }
        verifyNoInteractions(browsers, sessions, flows, records)
    }

    @Test
    fun missingWrongSwappedOrMalformedTokensAndEveryOtherMethodAreUnauthorized() {
        val mvc = mvc()
        for (host in hosts) {
            for ((path, token) in endpoints) {
                val swapped = if (token == healthToken) prometheusToken else healthToken
                for (header in listOf(
                    null,
                    "Bearer wrong",
                    "Bearer " + swapped,
                    "Basic " + token,
                    "Bearer ",
                    "Bearer  " + token,
                    "Bearer " + token + " ",
                )) {
                    val request = request(HttpMethod.GET, check + path).header("Host", host)
                    if (header != null) request.header("Authorization", header)
                    mvc.perform(request).andExpect(status().isUnauthorized)
                }
                for (method in listOf(
                    HttpMethod.HEAD,
                    HttpMethod.POST,
                    HttpMethod.PUT,
                    HttpMethod.PATCH,
                    HttpMethod.DELETE,
                    HttpMethod.OPTIONS,
                )) {
                    mvc
                        .perform(request(method, check + path).header("Host", host).header("Authorization", "Bearer " + token))
                        .andExpect(status().isUnauthorized)
                }
            }
        }
    }

    @Test
    fun pathsMustMatchExactlyWithoutAnyQueryAndBearerFailuresNeverRedirectToLogin() {
        val mvc = mvc()
        for ((path, token) in endpoints) {
            for (target in listOf("/", "/api/apps", path + "/", path + "/details", path.uppercase(), path + "?details=true", path + "?")) {
                mvc
                    .perform(
                        request(HttpMethod.GET, URI.create(check + target))
                            .header("Host", hosts.first())
                            .header("Authorization", "Bearer " + token)
                            .header("Sec-Fetch-Mode", "navigate")
                            .header("Sec-Fetch-Dest", "document"),
                    ).andExpect(status().isUnauthorized)
            }
        }
        mvc
            .perform(
                request(HttpMethod.GET, check + "/actuator/%68ealth")
                    .header("Host", hosts.first())
                    .header("Authorization", "Bearer " + healthToken),
            ).andExpect(status().isUnauthorized)
    }

    @Test
    fun browserCookieEvenIfEmptyExpiredOrDuplicatedPreventsServiceTokenFallback() {
        val mvc = mvc()
        for (cookie in listOf("", "expired-browser")) {
            mvc
                .perform(
                    request(HttpMethod.GET, check + "/actuator/health")
                        .header("Host", hosts.first())
                        .header("Authorization", "Bearer " + healthToken)
                        .cookie(Cookie(BrowserCookies.NAME, cookie)),
                ).andExpect(status().isUnauthorized)
        }
        mvc
            .perform(
                request(HttpMethod.GET, check + "/actuator/health")
                    .header("Host", hosts.first())
                    .header("Authorization", "Bearer " + healthToken)
                    .cookie(Cookie(BrowserCookies.NAME, "one"), Cookie(BrowserCookies.NAME, "two")),
            ).andExpect(status().isUnauthorized)
    }

    @Test
    fun duplicateAuthorizationHeadersAreRejectedAndUnconfiguredTokensStayDisabled() {
        for (mvc in listOf(mvc(), mvc(AppAccessProperties()))) {
            mvc
                .perform(
                    request(HttpMethod.GET, check + "/actuator/health")
                        .header("Host", hosts.first())
                        .header("Authorization", "Bearer " + healthToken, "Bearer " + prometheusToken),
                ).andExpect(status().isUnauthorized)
        }
        for ((path, token) in endpoints) {
            mvc(AppAccessProperties())
                .perform(request(HttpMethod.GET, check + path).header("Host", hosts.first()).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized)
        }
    }

    @Test
    fun serviceTokensStillRequireDeployedAppAndStorageFailuresRemain503() {
        val mvc = mvc()
        mvc
            .perform(
                request(HttpMethod.GET, check + "/actuator/health").header("Host", "unknown.gscode.co.kr").header(
                    "Authorization",
                    "Bearer " + healthToken,
                ),
            ).andExpect(status().isNotFound)
        for (host in hosts) {
            for (unavailable in listOf(
                app.copy(status = "STOPPED"),
                app.copy(status = "ARCHIVED"),
                app.copy(status = "DISPOSED"),
                app.copy(developmentImage = null, publicImage = null),
            )) {
                given(cache.app("sales")).willReturn(unavailable)
                mvc
                    .perform(
                        request(HttpMethod.GET, check + "/actuator/health").header("Host", host).header(
                            "Authorization",
                            "Bearer " + healthToken,
                        ),
                    ).andExpect(status().isNotFound)
            }
        }
        given(cache.app("sales")).willThrow(DataAccessResourceFailureException("unavailable"))
        mvc
            .perform(
                request(HttpMethod.GET, check + "/actuator/health").header("Host", hosts.first()).header(
                    "Authorization",
                    "Bearer " + healthToken,
                ),
            ).andExpect(status().isServiceUnavailable)
    }

    @Test
    fun configurationRejectsWeakOrSharedTokensAndDoesNotPrintSecrets() {
        assertFailsWith<IllegalArgumentException> { AppServiceTokenProperties("short", prometheusToken) }
        assertFailsWith<IllegalArgumentException> { AppServiceTokenProperties(healthToken, "short") }
        assertFailsWith<IllegalArgumentException> { AppServiceTokenProperties(healthToken, healthToken) }
        assertFalse(properties.toString().contains(healthToken))
        assertFalse(properties.toString().contains(prometheusToken))
    }
}
