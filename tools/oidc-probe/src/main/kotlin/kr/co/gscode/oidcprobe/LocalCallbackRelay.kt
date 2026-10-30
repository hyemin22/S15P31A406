package kr.co.gscode.oidcprobe

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["probe.mode"], havingValue = "relay")
class RelaySecurity {
    @Bean
    fun relayFilterChain(http: HttpSecurity): SecurityFilterChain =
        http
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .requestCache { it.disable() }
            .build()
}

/** localhost에는 인증 코드만 도착하며 로그인 세션 쿠키와 토큰 교환은 HTTPS 인증 서버가 처리합니다. */
@RestController
@ConditionalOnProperty(name = ["probe.mode"], havingValue = "relay")
class LocalCallbackRelay(
    @Value("\${probe.auth-origin}") private val authOrigin: String,
) {
    init {
        require(authOrigin in setOf("https://localhost:8082", "https://auth.gscode.localhost")) {
            "중계 대상은 로컬 HTTPS 인증 서버 주소만 사용할 수 있습니다."
        }
    }

    @GetMapping("/probe")
    fun start(response: HttpServletResponse) {
        headers(response)
        response.sendRedirect("$authOrigin/oauth2/authorization/entra-corp")
    }

    @GetMapping("/auth/callback")
    fun callback(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        headers(response)

        fun single(
            name: String,
            max: Int,
        ): String? = request.getParameterValues(name)?.singleOrNull()?.takeIf { it.isNotBlank() && it.length <= max }

        val state = single("state", 512)
        val code = single("code", 8192)
        val error = single("error", 100)?.takeIf { it.matches(Regex("[a-z_]+")) }
        if (state == null ||
            (code == null) == (error == null) ||
            (request.getParameterValues("code") != null && code == null) ||
            (request.getParameterValues("error") != null && error == null)
        ) {
            response.status = 400
            return
        }
        val parameters = linkedMapOf("state" to state)
        if (code != null) parameters["code"] = code else parameters["error"] = requireNotNull(error)
        val query =
            parameters.entries.joinToString("&") { (key, value) ->
                "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
            }
        response.sendRedirect("$authOrigin/login/oauth2/code/entra-corp?$query")
    }

    private fun headers(response: HttpServletResponse) {
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("Referrer-Policy", "no-referrer")
        response.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
    }
}
