package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.controller.AppAccessController
import kr.co.gscode.auth.appaccess.controller.AppAccessErrors
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessEnvironment
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessPolicy
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.appaccess.service.AppDailyAccessRecorder
import kr.co.gscode.auth.appaccess.service.AuthorizedAppAccess
import kr.co.gscode.auth.security.SecurityErrors
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

class AppAccessControllerTests {
    private val access = mock(AppAccessService::class.java)
    private val records = mock(AppDailyAccessRecorder::class.java)
    private val identity = AuthorizedAppAccess(101, AppAccessEnvironment.DEV, 42)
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
            SecurityErrors(JsonMapper.builder().build()),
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
                    records,
                ),
            ).setControllerAdvice(errors)
            .build()
    private val host = "sales.dev.gscode.co.kr"
    private val check = "/internal/v1/app-access/check/dashboard?a=1"

    @Test
    fun onlyAuthorizedDocumentNavigationRecordsAccessAfterOriginValidation() {
        given(access.authorize(host, "browser-token")).willReturn(identity)
        mvc
            .get(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect { status { isOk() } }
        org.mockito.Mockito
            .verify(records)
            .record(identity)
    }

    @Test
    fun apiAssetsHeadMutationsAndDeniedOriginsNeverRecordAccess() {
        given(access.authorize(host, "browser-token")).willReturn(identity)
        val requests =
            listOf(
                Triple("GET", "cors", "empty"),
                Triple("GET", "no-cors", "script"),
                Triple("GET", "", ""),
                Triple("HEAD", "navigate", "document"),
                Triple("POST", "navigate", "document"),
            )
        for ((method, mode, destination) in requests) {
            mvc
                .perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .request(
                            org.springframework.http.HttpMethod
                                .valueOf(method),
                            check,
                        ).header("Host", host)
                        .header("Origin", "https://" + host)
                        .header("Sec-Fetch-Mode", mode)
                        .header("Sec-Fetch-Dest", destination)
                        .cookie(Cookie(BrowserCookies.NAME, "browser-token")),
                ).andExpect(
                    org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .status()
                        .isOk,
                )
        }
        mvc
            .get(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                header("Origin", "https://other.example.invalid")
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect { status { isForbidden() } }
        for (status in listOf(401, 403, 404, 503)) {
            org.mockito.Mockito
                .doThrow(AppAccessFailure(status))
                .`when`(access)
                .authorize(host, "browser-token")
            mvc
                .get(check) {
                    header("Host", host)
                    cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                    header("Sec-Fetch-Mode", "navigate")
                    header("Sec-Fetch-Dest", "document")
                }.andExpect {
                    status { if (status == 401) isFound() else isEqualTo(status) }
                }
        }
        org.mockito.Mockito.verifyNoInteractions(records)
    }

    @Test
    fun authorizedIframeNavigationRecordsAnAppVisitWithoutChangingAccessChecks() {
        given(access.authorize(host, "browser-token")).willReturn(identity)
        mvc
            .get(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "iframe")
            }.andExpect { status { isOk() } }
        org.mockito.Mockito
            .verify(records)
            .record(identity)
    }

    @Test
    fun onlyDocumentAndIframeNavigationRedirectWhileApiAndMutationsNeverReplay() {
        given(access.authorize(host, null)).willThrow(AppAccessFailure(401))
        // 포털 앱 보기의 iframe도 주소창 이동과 같은 로그인 시작 주소로 갑니다(S15P31A406-362).
        for (destination in listOf("document", "iframe")) {
            mvc
                .get(check) {
                    header("Host", host)
                    header("Sec-Fetch-Mode", "navigate")
                    header("Sec-Fetch-Dest", destination)
                }.andExpect {
                    status { isFound() }
                    redirectedUrl("https://sales.dev.gscode.co.kr/_gscode/auth/start?returnPath=%2Fdashboard%3Fa%3D1")
                }
        }
        mvc.get(check) { header("Host", host) }.andExpect { status { isUnauthorized() } }
        for ((mode, destination) in listOf("no-cors" to "iframe", "navigate" to "embed", "navigate" to "frame", "cors" to "empty")) {
            mvc
                .get(check) {
                    header("Host", host)
                    header("Sec-Fetch-Mode", mode)
                    header("Sec-Fetch-Dest", destination)
                }.andExpect { status { isUnauthorized() } }
        }
        mvc
            .post(check) {
                header("Host", host)
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "iframe")
            }.andExpect { status { isUnauthorized() } }
        mvc
            .post(check) {
                header("Host", host)
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun dataRequestsGetShortJsonUnauthorizedWhileOtherRequestsKeepTheErrorPage() {
        given(access.authorize(host, null)).willThrow(AppAccessFailure(401))
        // fetch·XHR(Sec-Fetch-Dest: empty)이나 JSON을 원하는 요청에는 400KB가 넘는 오류 화면 대신 짧은 JSON을 줍니다(S15P31A406-405).
        val dataRequests =
            listOf(
                mapOf("Sec-Fetch-Mode" to "cors", "Sec-Fetch-Dest" to "empty"),
                mapOf("Accept" to "application/json, text/plain, */*"),
            )
        for (headers in dataRequests) {
            mvc
                .get(check) {
                    header("Host", host)
                    headers.forEach { (name, value) -> header(name, value) }
                }.andExpect {
                    status { isUnauthorized() }
                    content { contentTypeCompatibleWith("application/json") }
                    jsonPath("$.error.code") { value("ERR-COMMON-02") }
                    header { string("Cache-Control", "no-store") }
                }
        }
        val page =
            mvc
                .get(check) {
                    header("Host", host)
                    header("Sec-Fetch-Mode", "no-cors")
                    header("Sec-Fetch-Dest", "script")
                }.andExpect {
                    status { isUnauthorized() }
                    content { contentTypeCompatibleWith("text/html") }
                }.andReturn()
        assertTrue(page.response.contentAsString.startsWith("<!doctype html>"))
        assertTrue(page.response.contentAsString.contains("id=\"error-title\""))
        // 로그인한 뒤의 권한 부족 등 다른 상태는 지금처럼 화면을 줍니다.
        given(access.authorize(host, "browser-token")).willThrow(AppAccessFailure(403))
        mvc
            .get(check) {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, "browser-token"))
                header("Accept", "application/json")
            }.andExpect {
                status { isForbidden() }
                content { contentTypeCompatibleWith("text/html") }
            }
    }

    @Test
    fun credentialsNeverReachAppAndIdentityHeadersAreOverwritten() {
        given(
            access.authorize(host, "browser-token"),
        ).willReturn(identity)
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
                        records,
                    ),
                ).setControllerAdvice(errors)
                .build()
        localMvc
            .get("/api/v1/auth/apps/login?state=s") { header("Host", "localhost:8082") }
            .andExpect { status { isFound() } }
            .andExpect { redirectedUrl("/api/v1/auth/sso/login?appState=s") }
        // Entra는 iframe에 뜨지 않으므로 iframe에는 SSO 대신 포털이 알아챌 로그인 필요 화면을 줍니다(S15P31A406-362).
        localMvc
            .get("/api/v1/auth/apps/login?state=s") {
                header("Host", "localhost:8082")
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "iframe")
            }.andExpect {
                status { isUnauthorized() }
                header { doesNotExist("Location") }
                content { string(org.hamcrest.Matchers.containsString("status:401,reason:'login-required'}")) }
                header {
                    string(
                        "Content-Security-Policy",
                        org.hamcrest.Matchers.endsWith("frame-ancestors 'self' https://platform.example.invalid"),
                    )
                }
            }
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
            .willReturn(identity)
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
