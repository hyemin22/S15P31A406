package kr.co.gscode.auth.security

import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.controller.AppErrorPage
import kr.co.gscode.auth.mcp.BrowserSessionAuthenticationFilter
import org.springframework.boot.webmvc.error.ErrorController
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.RequestMapping

/**
 * 서블릿 오류 처리(`sendError`, 처리하지 못한 예외)를 원래 상태 코드 그대로 API 오류 형식으로 응답합니다.
 * 예외 메시지·스택 트레이스 등 내부 정보는 담지 않습니다.
 *
 * MCP 인가 요청이 도구로 되돌려 보낼 수 없는 오류(등록이 사라진 클라이언트, 등록과 다른 redirect_uri)로 끝나면
 * 브라우저에는 AI 도구에서 다시 연결하라는 화면을 보여 줍니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 */
@Controller
class ErrorResponseController(
    private val errors: SecurityErrors,
    private val pages: AppErrorPage,
) : ErrorController {
    @RequestMapping("\${server.error.path:/error}")
    fun error(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) as? Int ?: 500
        val path = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) as? String
        if (status == 400 && path == BrowserSessionAuthenticationFilter.AUTHORIZATION_PATH && acceptsHtml(request)) {
            pages.write(response, 400, MCP_RECONNECT_TITLE, MCP_RECONNECT_DESCRIPTION, MCP_RECONNECT_HINT)
            return
        }
        when {
            status == 400 -> errors.write(response, status, "ERR-COMMON-01", "잘못된 요청입니다.")
            status == 401 -> errors.write(response, status, "ERR-COMMON-02", "인증이 필요합니다.")
            status == 403 -> errors.write(response, status, "ERR-COMMON-03", "접근 권한이 없습니다.")
            status == 404 || status == 405 -> errors.write(response, status, "ERR-COMMON-04", "Endpoint가 존재하지 않습니다.")
            status in 400..499 -> errors.write(response, status, "ERR-COMMON-01", "잘못된 요청입니다.")
            else -> errors.write(response, status.takeIf { it in 500..599 } ?: 500, "ERR-COMMON-05", "알 수 없는 오류가 발생했습니다.")
        }
    }

    /** 주소창에서 연 브라우저 요청인지 봅니다. `*` 만 보낸 요청(curl 등)은 API 요청으로 봅니다. */
    private fun acceptsHtml(request: HttpServletRequest) =
        runCatching { MediaType.parseMediaTypes(request.getHeader(HttpHeaders.ACCEPT)) }
            .getOrDefault(emptyList())
            .any { !it.isWildcardType && it.includes(MediaType.TEXT_HTML) }

    private companion object {
        const val MCP_RECONNECT_TITLE = "AI 도구를 다시 연결해 주세요"
        const val MCP_RECONNECT_DESCRIPTION = "AI 도구의 연결 정보가 만료되었거나 이 서버와 맞지 않습니다."
        const val MCP_RECONNECT_HINT =
            "AI 도구에서 이 서버의 인증 정보를 지우고 다시 연결해 주세요. " +
                "Claude Code는 /mcp에서 이 서버를 고른 뒤 Clear authentication, Authenticate 순서로 누르면 됩니다."
    }
}
