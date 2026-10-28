package kr.co.gscode.auth.appaccess.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import kr.co.gscode.auth.session.config.AuthProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.header.HeaderWriterFilter
import org.springframework.web.filter.OncePerRequestFilter
import java.net.URI

@Configuration
class AppAccessSecurity(
    properties: AuthProperties,
) {
    private val portalOrigin = URI(properties.successUrl).let { "${it.scheme}://${it.rawAuthority}" }

    @Bean
    @Order(0)
    fun appAccessFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .securityMatcher("/internal/v1/app-access/**", "/_gscode/auth/**", "/api/v1/auth/apps/**")
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .csrf { it.disable() }
            // 오류 HTML은 CSP에서 정확한 포털 출처만 허용합니다. SAMEORIGIN/DENY가 이를 막지 않게 합니다.
            .headers { headers -> headers.frameOptions { it.disable() } }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .requestCache { it.disable() }
            .addFilterAfter(
                object : OncePerRequestFilter() {
                    override fun doFilterInternal(
                        request: HttpServletRequest,
                        response: HttpServletResponse,
                        chain: FilterChain,
                    ) {
                        response.setHeader("Cache-Control", "no-store")
                        response.setHeader("Referrer-Policy", "no-referrer")
                        response.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'")
                        chain.doFilter(request, PortalFrameRedirects(response, portalOrigin))
                    }
                },
                HeaderWriterFilter::class.java,
            )
        return http.build()
    }
}

/**
 * 포털 앱 보기의 iframe 안에서 앱 로그인 왕복(앱 start → 중앙 apps/login → 앱 callback)이 일어납니다(S15P31A406-362).
 * 리다이렉트는 화면을 그리지 않지만, 브라우저가 3xx에도 frame-ancestors를 적용해도 끊기지 않게 포털 출처 하나만 허용합니다.
 * 그 밖의 응답(JSON 등)은 계속 어느 프레임에도 열리지 않고, 오류 HTML은 AppErrorPage가 정한 출처만 허용합니다.
 */
private class PortalFrameRedirects(
    response: HttpServletResponse,
    private val portalOrigin: String,
) : HttpServletResponseWrapper(response) {
    override fun sendRedirect(location: String) {
        allowPortalFrame()
        super.sendRedirect(location)
    }

    override fun sendRedirect(
        location: String,
        sc: Int,
        clearBuffer: Boolean,
    ) {
        allowPortalFrame()
        super.sendRedirect(location, sc, clearBuffer)
    }

    private fun allowPortalFrame() =
        setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors $portalOrigin; base-uri 'none'")
}
