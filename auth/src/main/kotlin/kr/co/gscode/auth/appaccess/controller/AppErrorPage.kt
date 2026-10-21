package kr.co.gscode.auth.appaccess.controller

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.net.URI

/** 공통 Vue 화면을 빌드 시 HTML로 생성하므로 오류 응답에는 API·DB·외부 파일 요청이 필요 없습니다. */
@Component
class AppErrorPage(
    properties: AuthProperties,
) {
    private val homeUrl = HtmlUtils.htmlEscape(URI(properties.successUrl).resolve("/").toASCIIString())

    fun write(
        response: HttpServletResponse,
        status: Int,
    ) {
        val code = status.takeIf { it in supported } ?: 500
        response.status = code
        response.contentType = "text/html;charset=UTF-8"
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; font-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        )
        response.writer.write(requireNotNull(pages[code]).replace("__GSCODE_HOME_URL__", homeUrl))
    }

    private companion object {
        val supported = listOf(400, 401, 403, 404, 409, 429, 500, 502, 503, 504)
        val pages: Map<Int, String> by lazy {
            val css = resource("error.css")
            supported.associateWith { resource("$it.html").replace("__GSCODE_ERROR_CSS__", css) }
        }

        fun resource(name: String) = ClassPathResource("app-errors/$name").inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
