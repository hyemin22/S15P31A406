package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.controller.AppAccessController
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.repository.BrowserIdentity
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessPolicy
import kr.co.gscode.auth.appaccess.service.AppAccessService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Clock
import java.time.Instant
import java.util.UUID

class AppAccessControllerTests {
    private val access = mock(AppAccessService::class.java)
    private val properties = AppAccessProperties(enabled = true)
    private val policy = AppAccessPolicy(properties)
    private val errors =
        AppAccessErrors(
            kr.co.gscode.auth.appaccess.controller.AppErrorPage(
                kr.co.gscode.auth.session.config.AuthProperties(
                    listOf("https://platform.example.invalid"),
                    "https://platform.example.invalid/auth/callback",
                ),
            ),
        )
    private val mvc =
        MockMvcBuilders
            .standaloneSetup(
                AppAccessController(
                    access,
                    policy,
                    mock(AppLoginFlowRepository::class.java),
                    BrowserCookies(Clock.systemUTC()),
                    properties,
                ),
            ).setControllerAdvice(errors)
            .build()
    private val host = "sales.dev.gscode.co.kr"
    private val check = "/internal/v1/app-access/check/dashboard?a=1"

    @Test
    fun onlyDocumentNavigationRedirectsWhileApiAndMutationsNeverReplay() {
        given(access.authorize(host, null)).willThrow(AppAccessFailure(401))
        mvc
            .get(check) {
                header("Host", host)
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect {
                status { isFound() }
                redirectedUrl("https://sales.dev.gscode.co.kr/_gscode/auth/start?returnPath=%2Fdashboard%3Fa%3D1")
            }
        mvc.get(check) { header("Host", host) }.andExpect { status { isUnauthorized() } }
        mvc
            .post(check) {
                header("Host", host)
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun credentialsNeverReachAppAndIdentityHeadersAreOverwritten() {
        given(
            access.authorize(host, "browser-token"),
        ).willReturn(BrowserIdentity(UUID.randomUUID(), 42, Instant.now().plusSeconds(120), host))
        mvc
            .get(check) {
                header("Host", host)
                header("Authorization", "Bearer private-platform-token")
                header("X-GSCode-Member-Id", "1")
                cookie(Cookie(BrowserCookies.NAME, "browser-token"), Cookie("app-preference", "dark"))
            }.andExpect {
                status { isOk() }
                header {
                    string("Cookie", "app-preference=dark")
                    string("Authorization", "")
                    string("X-GSCode-Member-Id", "42")
                }
            }
        mvc
            .post(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                header("Origin", "https://other.gscode.co.kr")
            }.andExpect { status { isForbidden() } }
        mvc
            .post(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun storageFailureClosesAccessAndForwardedHostIsNotTrusted() {
        given(access.authorize(host, null)).willThrow(DataAccessResourceFailureException("unavailable"))
        mvc
            .get(check) {
                header("Host", host)
                header("Sec-Fetch-Mode", "navigate")
            }.andExpect { status { isServiceUnavailable() } }
        mvc.get(check) { header("X-Forwarded-Host", host) }.andExpect { status { isNotFound() } }
        mvc.get(check) { header("Host", host + ":443") }.andExpect { status { isNotFound() } }
    }

    @Test
    fun localCentralLoginAcceptsOnlyTheHostAuthServerAuthority() {
        val local = AppAccessProperties(enabled = true, baseDomain = "gscode.localhost", authOrigin = "https://localhost:8082")
        val localMvc =
            MockMvcBuilders
                .standaloneSetup(
                    AppAccessController(
                        access,
                        AppAccessPolicy(local),
                        mock(AppLoginFlowRepository::class.java),
                        BrowserCookies(Clock.systemUTC()),
                        local,
                    ),
                ).setControllerAdvice(errors)
                .build()
        localMvc
            .get("/api/v1/auth/apps/login?state=s") { header("Host", "localhost:8082") }
            .andExpect { status { isFound() } }
            .andExpect { redirectedUrl("/api/v1/auth/sso/login?appState=s") }
        for (other in listOf("localhost", "localhost:8083", "auth.gscode.localhost")) {
            localMvc.get("/api/v1/auth/apps/login?state=s") { header("Host", other) }.andExpect { status { isNotFound() } }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = ["GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"])
    fun everySupportedMethodRequiresAuthentication(method: String) {
        given(access.authorize(host, null)).willThrow(AppAccessFailure(401))
        mvc
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .request(
                        org.springframework.http.HttpMethod
                            .valueOf(method),
                        check,
                    ).header("Host", host),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .status()
                    .isUnauthorized,
            )
        org.mockito.Mockito
            .verify(access)
            .authorize(host, null)
    }

    @Test
    fun authorizedOptionsSanitizesCredentialsAndChecksOrigin() {
        given(access.authorize(host, "browser-token"))
            .willReturn(BrowserIdentity(UUID.randomUUID(), 42, Instant.now().plusSeconds(120), host))
        mvc
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .options(check)
                    .header("Host", host)
                    .header("Authorization", "Bearer private-platform-token")
                    .header("X-GSCode-Member-Id", "1")
                    .header("Origin", "https://" + host)
                    .cookie(Cookie(BrowserCookies.NAME, "browser-token"), Cookie("app-preference", "dark")),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .status()
                    .isOk,
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .header()
                    .string("Cookie", "app-preference=dark"),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .header()
                    .string("Authorization", ""),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .header()
                    .string("X-GSCode-Member-Id", "42"),
            )
        mvc
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .options(check)
                    .header("Host", host)
                    .header("Origin", "https://other.example.invalid")
                    .cookie(Cookie(BrowserCookies.NAME, "browser-token")),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .status()
                    .isForbidden,
            )
    }
}
