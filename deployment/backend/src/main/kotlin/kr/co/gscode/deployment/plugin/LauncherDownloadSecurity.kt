package kr.co.gscode.deployment.plugin

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher

/** 이 단일 POST는 Bearer 대신 컨트롤러가 설치기 전용 티켓을 검증한다. 조회·발급 API는 기존 JWT 필터를 유지한다. */
@Configuration(proxyBeanMethods = false)
class LauncherDownloadSecurity {
    @Bean
    @Order(2)
    fun installerDownloadSecurityFilterChain(http: HttpSecurity): SecurityFilterChain =
        http
            .securityMatcher(
                OrRequestMatcher(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, LauncherDownloadTickets.PATH),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, LauncherDownloadTickets.IDENTITY_PATH),
                ),
            ).csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .requestCache { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            // 같은 포털의 숨은 iframe이 오류 JSON을 읽어 재시도 안내를 표시한다. 다른 사이트의 framing은 거절한다.
            .headers { it.frameOptions { frame -> frame.sameOrigin() } }
            .build()
}
