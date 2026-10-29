package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.controller.RefreshCookies
import kr.co.gscode.auth.session.service.RefreshGrant
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.BadCredentialsException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthConfigurationTests {
    @Test
    fun oidcSessionCookieCannotBeWeakenedByEnvironmentOverrides() {
        val browser = AuthProperties(listOf("https://gscode.localhost:5173"), "https://gscode.localhost:5173/auth/callback")
        val oidc =
            kr.co.gscode.auth.oidc
                .OidcProperties()
        for ((key, value) in listOf(
            "name" to "JSESSIONID",
            "path" to "/login",
            "domain" to "example.invalid",
            "secure" to "false",
            "http-only" to "false",
            "same-site" to "none",
        )) {
            val environment =
                org.springframework.mock.env
                    .MockEnvironment()
                    .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                    .withProperty("server.servlet.session.cookie.$key", value)
                    .apply { setActiveProfiles("local") }
            assertFailsWith<IllegalArgumentException> {
                kr.co.gscode.auth.security
                    .AuthEnvironmentConfiguration(environment, browser, oidc)
            }
        }
        val environment =
            org.springframework.mock.env
                .MockEnvironment()
                .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
                .withProperty("server.servlet.session.tracking-modes", "cookie,url")
                .apply { setActiveProfiles("local") }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.security
                .AuthEnvironmentConfiguration(environment, browser, oidc)
        }
    }

    @Test
    fun `환경 혼용과 배포 환경 OIDC 비활성화 및 비보안 쿠키를 차단한다`() {
        val browser = AuthProperties(listOf("https://gscode.localhost:5173"), "https://gscode.localhost:5173/auth/callback")
        val oidc =
            kr.co.gscode.auth.oidc
                .OidcProperties()
        val local =
            org.springframework.mock.env
                .MockEnvironment()
                .withProperty("server.servlet.session.cookie.same-site", "lax")
                .withProperty("server.servlet.session.cookie.name", "__Host-gscode_oidc")
        local.setActiveProfiles("local")
        kr.co.gscode.auth.security
            .AuthEnvironmentConfiguration(local, browser, oidc)
        for (profiles in listOf(arrayOf("local", "dev"), arrayOf("dev", "prod"), arrayOf("dev"), arrayOf("prod"))) {
            val env =
                org.springframework.mock.env
                    .MockEnvironment()
            env.setActiveProfiles(*profiles)
            assertFailsWith<IllegalArgumentException> {
                kr.co.gscode.auth.security
                    .AuthEnvironmentConfiguration(env, browser, oidc)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.security
                .AuthEnvironmentConfiguration(local, browser.copy(secureCookie = false), oidc)
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.security.AuthEnvironmentConfiguration(
                local.withProperty("server.servlet.session.cookie.same-site", "none"),
                browser,
                oidc,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.oidc.OidcProperties(
                redirectBaseUrl = TestOidc.BASE_URL,
                dev =
                    kr.co.gscode.auth.oidc
                        .OidcRegistrationProperties(issuerUri = TestOidc.ISSUER),
            )
        }
    }

    @Test
    fun `운영 쿠키는 Host 접두사 조건을 지키며 중복 쿠키는 거부한다`() {
        val properties = AuthProperties(listOf("https://portal.example.invalid"), "https://portal.example.invalid/auth/callback")
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val cookies =
            RefreshCookies(
                properties,
                Clock.fixed(now, ZoneOffset.UTC),
                kr.co.gscode.auth.appaccess.controller
                    .BrowserCookies(Clock.fixed(now, ZoneOffset.UTC)),
            )
        val response = MockHttpServletResponse()
        cookies.set(response, RefreshGrant("synthetic", now.plusSeconds(100)))
        val header = requireNotNull(response.getHeader("Set-Cookie"))
        assertTrue(header.startsWith("__Host-gscode_refresh="))
        assertTrue(header.contains("Path=/;"))
        assertTrue(header.contains("Secure"))
        assertTrue(header.contains("HttpOnly"))
        assertTrue(header.contains("SameSite=Strict"))
        assertTrue(!header.contains("Domain="))
        val request = MockHttpServletRequest()
        request.setCookies(Cookie(RefreshCookies.NAME, "local-token"))
        assertNull(cookies.read(request))
        request.setCookies(Cookie("__Host-gscode_refresh", "synthetic"))
        assertEquals("synthetic", cookies.read(request))
        request.setCookies(Cookie("__Host-gscode_refresh", "one"), Cookie("__Host-gscode_refresh", "two"))
        assertFailsWith<BadCredentialsException> { cookies.read(request) }
    }

    @Test
    fun `와일드카드 HTTP 운영 출처와 외부 리다이렉트는 설정 단계에서 거부한다`() {
        assertFailsWith<IllegalArgumentException> {
            AuthProperties(listOf("https://*.example.invalid"), "https://portal.example.invalid/callback")
        }
        assertFailsWith<IllegalArgumentException> {
            AuthProperties(listOf("http://portal.example.invalid"), "http://portal.example.invalid/callback")
        }
        assertFailsWith<IllegalArgumentException> {
            AuthProperties(listOf("https://portal.example.invalid"), "https://other.example.invalid/callback")
        }
    }
}
