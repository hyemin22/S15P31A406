package kr.co.gscode.auth.appaccess.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.header.HeaderWriterFilter
import org.springframework.web.filter.OncePerRequestFilter

@Configuration
class AppAccessSecurity {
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
                        chain.doFilter(request, response)
                    }
                },
                HeaderWriterFilter::class.java,
            )
        return http.build()
    }
}
