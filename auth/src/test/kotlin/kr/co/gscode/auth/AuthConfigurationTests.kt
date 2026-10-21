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
    fun `환경 혼용과 배포 환경 SAML 비활성화 및 비보안 쿠키를 차단한다`() {
        val browser = AuthProperties(listOf("https://localhost:5173"), "https://localhost:5173/auth/callback")
        val saml =
            kr.co.gscode.auth.saml
                .SamlProperties()
        val local =
            org.springframework.mock.env
                .MockEnvironment()
                .withProperty("server.servlet.session.cookie.same-site", "none")
        local.setActiveProfiles("local")
        kr.co.gscode.auth.security
            .AuthEnvironmentConfiguration(local, browser, saml)
        for (profiles in listOf(arrayOf("local", "dev"), arrayOf("dev", "prod"), arrayOf("dev"), arrayOf("prod"))) {
            val env =
                org.springframework.mock.env
                    .MockEnvironment()
            env.setActiveProfiles(*profiles)
            assertFailsWith<IllegalArgumentException> {
                kr.co.gscode.auth.security
                    .AuthEnvironmentConfiguration(env, browser, saml)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.security
                .AuthEnvironmentConfiguration(local, browser.copy(secureCookie = false), saml)
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.security.AuthEnvironmentConfiguration(
                local.withProperty("server.servlet.session.cookie.same-site", "lax"),
                browser,
                saml,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            kr.co.gscode.auth.saml
                .SamlProperties(enabled = true)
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
