package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.controller.AppErrorPage
import kr.co.gscode.auth.session.config.AuthProperties
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletResponse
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
    fun everyErrorKeepsItsHttpStatusAndWorksWithoutScriptsOrExternalAssets() {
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
            assertTrue(body.contains("data:font/woff2;base64,"))
            assertTrue(body.contains("aria-labelledby=\"error-title\""))
            assertFalse(body.contains("__GSCODE_"))
            assertFalse(body.contains("<script", ignoreCase = true))
            assertFalse(body.contains("<link", ignoreCase = true))
            assertFalse(Regex("url\\((?!['\"]?data:)", RegexOption.IGNORE_CASE).containsMatchIn(body))
        }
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
    }

    @Test
    fun unknownStatusFallsBackToGeneralError() {
        val response = MockHttpServletResponse()
        page.write(response, 999)
        assertEquals(500, response.status)
        assertTrue(response.contentAsString.contains("<title>500"))
    }
}
