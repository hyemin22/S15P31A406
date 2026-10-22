package kr.co.gscode.deployment.mcp

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/**
 * `/mcp` 호출을 연결(토큰의 `sid`)마다 1분에 [McpResourceProperties.requestsPerMinute]번으로 제한합니다(기능 명세 「MCP 호출 제한」).
 * 넘으면 429와 `Retry-After`(다음 분까지 남은 초)로 응답합니다. 도구가 내부에서 부르는 `/api/v1`은 세지 않습니다.
 * 파드마다 따로 세므로 여러 파드로 늘리면 실제 한도는 파드 수만큼 커집니다. 보안 필터 뒤에서 돌아 인증한 요청만 셉니다.
 */
@Component
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1)
class McpRateLimitFilter(
    private val properties: McpResourceProperties,
    private val clock: Clock = Clock.systemUTC(),
) : OncePerRequestFilter() {
    private val windows = ConcurrentHashMap<String, Window>()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI != McpResourceProperties.MCP_PATH

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val connection =
            (SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken)
                ?.token
                ?.getClaimAsString(PlatformClaims.SESSION_ID)
        if (connection == null) {
            filterChain.doFilter(request, response)
            return
        }
        val now = clock.millis()
        val minute = now / MINUTE_MILLIS
        if (windows.size > MAX_TRACKED) windows.entries.removeIf { it.value.minute < minute }
        val window = windows.compute(connection) { _, current -> current?.takeIf { it.minute == minute }?.next() ?: Window(minute, 1) }!!
        if (window.count > properties.requestsPerMinute) {
            response.status = HttpStatus.TOO_MANY_REQUESTS.value()
            response.setHeader(HttpHeaders.RETRY_AFTER, ((MINUTE_MILLIS - now % MINUTE_MILLIS + 999) / 1000).toString())
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = Charsets.UTF_8.name()
            response.writer.write(TOO_MANY_REQUESTS_BODY)
            return
        }
        filterChain.doFilter(request, response)
    }

    private data class Window(
        val minute: Long,
        val count: Int,
    ) {
        fun next() = copy(count = count + 1)
    }

    private companion object {
        const val MINUTE_MILLIS = 60_000L

        /** 이보다 많은 연결을 세고 있으면 지난 분의 기록을 지웁니다. */
        const val MAX_TRACKED = 10_000
        const val TOO_MANY_REQUESTS_BODY =
            """{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"MCP 호출이 너무 많습니다. 잠시 후 다시 시도해 주세요."}}"""
    }
}
