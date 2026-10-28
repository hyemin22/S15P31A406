package kr.co.gscode.auth.appaccess.controller

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/** 공통 Vue 화면을 빌드 시 HTML로 생성하므로 오류 응답에는 API·DB·외부 파일 요청이 필요 없습니다. */
@Component
class AppErrorPage(
    properties: AuthProperties,
) {
    private val homeUrl = HtmlUtils.htmlEscape(URI(properties.successUrl).resolve("/").toASCIIString())
    private val portalOrigin = URI(properties.successUrl).let { "${it.scheme}://${it.rawAuthority}" }

    fun write(
        response: HttpServletResponse,
        status: Int,
    ) = write(response, status) { it }

    /**
     * 같은 화면에 제목과 안내 문구만 바꿔 보여 줍니다. 화면에 넣은 폰트는 기존 화면에 쓰인 글자 범위만 담으므로,
     * 문구가 그 범위를 벗어난 글자를 쓰면 그 글자만 기본 폰트로 보입니다.
     */
    fun write(
        response: HttpServletResponse,
        status: Int,
        title: String,
        description: String,
        hint: String,
    ) = write(response, status) { page ->
        listOf(
            Regex("(<title>\\d+ · )[^<]*( \\| GSCode</title>)") to title,
            Regex("(<h1 id=\"error-title\">)[^<]*(</h1>)") to title,
            Regex("(<p class=\"error-description\">)[^<]*(</p>)") to description,
            Regex("(<p class=\"error-hint\">)[^<]*(</p>)") to hint,
        ).fold(page) { html, (element, text) ->
            html.replace(element) { it.groupValues[1] + HtmlUtils.htmlEscape(text) + it.groupValues[2] }
        }
    }

    /**
     * 포털 앱 보기의 iframe 안에서 앱 로그인을 이어 가려면 중앙 로그인(Entra)이 필요하다고 알립니다(S15P31A406-362).
     * Entra는 iframe에 뜨지 않으므로 포털이 이 알림을 받으면 창 전체를 앱 주소로 옮깁니다. 다른 401은 이 표시가 없습니다.
     */
    fun loginRequired(response: HttpServletResponse) = write(response, 401, ",reason:'$LOGIN_REQUIRED'") { it }

    private fun write(
        response: HttpServletResponse,
        status: Int,
        customize: (String) -> String,
    ) = write(response, status, "", customize)

    private fun write(
        response: HttpServletResponse,
        status: Int,
        detail: String,
        customize: (String) -> String,
    ) {
        val code = status.takeIf { it in supported } ?: 500
        // 포털은 iframe의 응답을 읽을 수 없습니다. 상태만 정해진 포털 출처에 알리며 토큰·URL·사용자 정보는 보내지 않습니다.
        val script =
            "if(window.parent!==window){window.parent.postMessage({type:'gscode:app-status',status:$code$detail},'$portalOrigin')}"
        val scriptHash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray(Charsets.UTF_8)))
        response.status = code
        response.contentType = "text/html;charset=UTF-8"
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader(
            "Content-Security-Policy",
            "default-src 'none'; script-src 'sha256-$scriptHash'; style-src 'unsafe-inline'; font-src data:; img-src data:; " +
                "base-uri 'none'; form-action 'none'; frame-ancestors 'self' $portalOrigin",
        )
        response.writer.write(
            customize(requireNotNull(pages[code]))
                .replace("__GSCODE_HOME_URL__", homeUrl)
                .replace("</body>", "<script>$script</script></body>"),
        )
    }

    companion object {
        /** 포털이 창 전체 이동을 고르는 401 사유입니다. deployment/frontend의 lib/appFrame.ts와 같은 값입니다. */
        const val LOGIN_REQUIRED = "login-required"

        private val supported = listOf(400, 401, 403, 404, 409, 429, 500, 502, 503, 504)
        private val pages: Map<Int, String> by lazy {
            val css = resource("error.css")
            supported.associateWith { resource("$it.html").replace("__GSCODE_ERROR_CSS__", css) }
        }

        private fun resource(name: String) =
            ClassPathResource("app-errors/$name").inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
