package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.controller.AppErrorPage
import kr.co.gscode.auth.session.config.AuthProperties
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletResponse
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppErrorPageTests {
    private val page =
        AppErrorPage(
            AuthProperties(
                listOf("https://platform.example.invalid"),
                "https://platform.example.invalid/auth/callback",
            ),
        )

    @Test
    fun everyErrorKeepsItsHttpStatusAndVisibleMessageWithoutExternalAssets() {
        for (status in listOf(400, 401, 403, 404, 409, 429, 500, 502, 503, 504)) {
            val response = MockHttpServletResponse()
            page.write(response, status)
            val body = response.contentAsString
            assertEquals(status, response.status)
            assertEquals("text/html;charset=UTF-8", response.contentType)
            assertEquals("no-store", response.getHeader("Cache-Control"))
            assertEquals("no-referrer", response.getHeader("Referrer-Policy"))
            assertTrue(body.contains("lang=\"ko\""))
            assertTrue(body.contains("<title>$status"))
            assertTrue(body.contains("href=\"https://platform.example.invalid/\""))
            assertFalse(body.contains("@font-face"))
            assertTrue(body.contains("aria-labelledby=\"error-title\""))
            assertFalse(body.contains("__GSCODE_"))
            assertTrue(body.contains("type:'gscode:app-status',status:$status"))
            assertTrue(body.contains("<link rel=\"icon\" href=\"data:image/svg+xml;base64,"))
            assertTrue(Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(body).all { it.value.contains("href=\"data:") })
            assertFalse(Regex("url\\((?!['\"]?data:)", RegexOption.IGNORE_CASE).containsMatchIn(body))
        }
    }

    @Test
    fun everyErrorPageStaysSmallBecauseFontsAreNotEmbedded() {
        // 로그인 전(익명) 요청마다 보내는 화면이라 크기를 묶어 둡니다. 글꼴을 넣었을 때는 약 408KB였습니다(S15P31A406-597).
        for (status in listOf(400, 401, 403, 404, 409, 429, 500, 502, 503, 504)) {
            val response = MockHttpServletResponse()
            page.write(response, status)
            val bytes = response.contentAsByteArray.size
            assertTrue(bytes < MAX_PAGE_BYTES, "$status 화면이 $bytes 바이트입니다. 상한은 $MAX_PAGE_BYTES 바이트입니다.")
        }
        val response = MockHttpServletResponse()
        page.loginRequired(response)
        assertTrue(response.contentAsByteArray.size < MAX_PAGE_BYTES)
    }

    @Test
    fun onlyTheConfiguredPortalReceivesStatusAndTheExactScriptHashIsAllowed() {
        val response = MockHttpServletResponse()
        page.write(response, 401)
        val script = Regex("<script>(.*?)</script>").find(response.contentAsString)?.groupValues?.get(1)
        requireNotNull(script)
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray(Charsets.UTF_8)))
        val csp = requireNotNull(response.getHeader("Content-Security-Policy"))
        assertTrue(csp.contains("script-src 'sha256-$hash'"))
        assertTrue(csp.contains("frame-ancestors 'self' https://platform.example.invalid"))
        assertTrue(script.contains("window.parent!==window"))
        assertTrue(script.contains("},'https://platform.example.invalid')"))
        for (value in listOf("memberId", "accessToken", "Cookie", "Authorization")) assertFalse(script.contains(value))
        assertFalse(Regex("script-src[^;]*unsafe-inline").containsMatchIn(csp))
    }

    @Test
    fun onlyLoginRequiredPageTellsThePortalToReopenTheWholeWindowWithItsOwnScriptHash() {
        val plain = MockHttpServletResponse().also { page.write(it, 401) }
        assertFalse(plain.contentAsString.contains("reason:"))
        val response = MockHttpServletResponse()
        page.loginRequired(response)
        assertEquals(401, response.status)
        val script = requireNotNull(Regex("<script>(.*?)</script>").find(response.contentAsString)?.groupValues?.get(1))
        assertEquals(
            "if(window.parent!==window){window.parent.postMessage({type:'gscode:app-status',status:401," +
                "reason:'login-required'},'https://platform.example.invalid')}",
            script,
        )
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray(Charsets.UTF_8)))
        val csp = requireNotNull(response.getHeader("Content-Security-Policy"))
        assertTrue(csp.contains("script-src 'sha256-$hash'"))
        assertTrue(csp.endsWith("frame-ancestors 'self' https://platform.example.invalid"))
        assertTrue(response.contentAsString.contains("<title>401"))
    }

    @Test
    fun accessDeniedPageExplainsWhatToDoAndUsesTheConfiguredPlatformOrigin() {
        val response = MockHttpServletResponse()
        page.write(response, 403)
        assertTrue(response.contentAsString.contains("접근 권한이 없어요"))
        assertTrue(response.contentAsString.contains("담당자에게 문의해 주세요"))
        assertTrue(response.contentAsString.contains("플랫폼 홈으로"))
        assertFalse(response.contentAsString.contains("platform.example.invalid/auth/callback"))
        assertTrue(requireNotNull(response.getHeader("Content-Security-Policy")).contains("default-src 'none'"))
        assertTrue(requireNotNull(response.getHeader("Content-Security-Policy")).contains("img-src data:;"))
    }

    @Test
    fun customTextReplacesOnlyTheMessageAndIsEscaped() {
        val response = MockHttpServletResponse()
        page.write(response, 400, "다시 연결해 주세요", "연결 정보가 <만료>되었습니다.", "/mcp에서 \$1 다시 연결하세요.")
        val body = response.contentAsString
        assertEquals(400, response.status)
        assertTrue(body.contains("<title>400 · 다시 연결해 주세요 | GSCode</title>"))
        assertTrue(body.contains("<h1 id=\"error-title\">다시 연결해 주세요</h1>"))
        assertTrue(body.contains("<p class=\"error-description\">연결 정보가 &lt;만료&gt;되었습니다.</p>"))
        assertTrue(body.contains("<p class=\"error-hint\">/mcp에서 \$1 다시 연결하세요.</p>"))
        assertFalse(body.contains("로그인 요청이 만료되었거나"))
        assertTrue(body.contains("플랫폼 홈으로"))
    }

    @Test
    fun unknownStatusFallsBackToGeneralError() {
        val response = MockHttpServletResponse()
        page.write(response, 999)
        assertEquals(500, response.status)
        assertTrue(response.contentAsString.contains("<title>500"))
    }

    private companion object {
        const val MAX_PAGE_BYTES = 64 * 1024
    }
}
