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
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.common.auth.ThumbnailCaptureJwt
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
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class AppServiceTokenTests {
    private val healthToken = InstrumentationTestTokens.health
    private val prometheusToken = InstrumentationTestTokens.prometheus
    private val captureKey = "c".repeat(48)
    private val properties = AppAccessProperties(serviceTokens = AppServiceTokenProperties(healthToken, prometheusToken, captureKey))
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
                mock(kr.co.gscode.auth.appaccess.repository.AppAccessSnapshotRepository::class.java),
            )
        return MockMvcBuilders
            .standaloneSetup(AppAccessController(access, policy, flows, BrowserCookies(Clock.systemUTC()), configuration, records))
            .setControllerAdvice(
                AppAccessErrors(
                    AppErrorPage(AuthProperties(listOf("https://portal.example.invalid"), "https://portal.example.invalid/callback")),
                    SecurityErrors(JsonMapper.builder().build()),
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
            // 중지를 마친 앱의 확인용 주소는 작업이 없으면 열리므로(S15P31A406-399) 작업 중인 중지 앱으로 닫힘을 봅니다.
            for (unavailable in listOf(
                app.copy(status = "STOPPED", inOperation = true),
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

    @Test
    fun captureTokenOpensAnyPathOfItsDevelopmentHostForReadsOnlyAndStripsCredentials() {
        val mvc = mvc()
        val token = ThumbnailCaptureJwt.issue(captureKey, app.appId, "sales.dev.gscode.co.kr")
        for (target in listOf("", "/", "/assets/index-1.js", "/api/sales?region=seoul", "/_gscode/shell/index.js")) {
            for (method in listOf(HttpMethod.GET, HttpMethod.HEAD)) {
                val response =
                    mvc
                        .perform(
                            request(method, URI.create(check + target))
                                .header("Host", "sales.dev.gscode.co.kr")
                                .header("Authorization", "Bearer " + token)
                                .header("Sec-Fetch-Mode", "navigate")
                                .header("Sec-Fetch-Dest", "document")
                                .header("X-GSCode-Member-Id", "999"),
                        ).andExpect(status().isOk)
                        .andReturn()
                        .response
                assertEquals("", response.getHeader("Authorization"))
                assertEquals("", response.getHeader("X-GSCode-Member-Id"))
            }
        }
        verifyNoInteractions(browsers, sessions, flows, records)
    }

    @Test
    fun captureTokenIsRejectedOnPublicHostOtherAppsWritesActuatorAndWithoutKey() {
        val mvc = mvc()
        val token = ThumbnailCaptureJwt.issue(captureKey, app.appId, "sales.dev.gscode.co.kr")
        val otherApp = ThumbnailCaptureJwt.issue(captureKey, app.appId + 1, "sales.dev.gscode.co.kr")
        val otherHost = ThumbnailCaptureJwt.issue(captureKey, app.appId, "orders.dev.gscode.co.kr")
        val wrongKey = ThumbnailCaptureJwt.issue("w".repeat(48), app.appId, "sales.dev.gscode.co.kr")
        val cases =
            listOf(
                Triple(HttpMethod.GET, "sales.gscode.co.kr", token),
                Triple(HttpMethod.GET, "sales.dev.gscode.co.kr", otherApp),
                Triple(HttpMethod.GET, "sales.dev.gscode.co.kr", otherHost),
                Triple(HttpMethod.GET, "sales.dev.gscode.co.kr", wrongKey),
                Triple(HttpMethod.GET, "sales.dev.gscode.co.kr", healthToken),
                Triple(HttpMethod.POST, "sales.dev.gscode.co.kr", token),
                Triple(HttpMethod.PUT, "sales.dev.gscode.co.kr", token),
                Triple(HttpMethod.DELETE, "sales.dev.gscode.co.kr", token),
                Triple(HttpMethod.OPTIONS, "sales.dev.gscode.co.kr", token),
            )
        for ((method, host, bearer) in cases) {
            mvc
                .perform(request(method, check + "/").header("Host", host).header("Authorization", "Bearer " + bearer))
                .andExpect(status().isUnauthorized)
        }
        // 계측 경로는 계측 JWT만 받습니다.
        mvc
            .perform(
                request(HttpMethod.GET, check + "/actuator/health")
                    .header("Host", "sales.dev.gscode.co.kr")
                    .header("Authorization", "Bearer " + token),
            ).andExpect(status().isUnauthorized)
        // 비밀키를 설정하지 않으면 촬영 토큰을 받지 않습니다.
        mvc(AppAccessProperties(serviceTokens = AppServiceTokenProperties(healthToken, prometheusToken)))
            .perform(
                request(HttpMethod.GET, check + "/").header("Host", "sales.dev.gscode.co.kr").header("Authorization", "Bearer " + token),
            ).andExpect(status().isUnauthorized)
        // 확인용 배포가 없는 앱은 촬영 토큰이 맞아도 404입니다.
        given(cache.app("sales")).willReturn(app.copy(developmentImage = null))
        mvc
            .perform(
                request(HttpMethod.GET, check + "/").header("Host", "sales.dev.gscode.co.kr").header("Authorization", "Bearer " + token),
            ).andExpect(status().isNotFound)
    }

    @Test
    fun captureKeyMustBeLongEnoughAndIsNotPrinted() {
        assertFailsWith<IllegalArgumentException> { AppServiceTokenProperties(thumbnailCaptureKey = "short") }
        assertFalse(properties.toString().contains(captureKey))
    }
}
