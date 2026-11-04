package kr.co.gscode.deployment.webhook

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.deployment.argocd.ArgoCdProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.JenkinsProperties
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.security.MessageDigest

/**
 * 웹훅 요청의 시크릿 토큰 헤더(`X-GSCode-Webhook-Token`)를 확인합니다. 토큰이 없거나 다르면 ERR-HOOK-01(401)입니다.
 * 인증하지 않은 요청에는 본문 검증 결과도 알려 주지 않도록, 본문을 읽기 전(컨트롤러 호출 전)에 확인합니다.
 */
class WebhookTokenInterceptor(
    private val expectedToken: String,
) : HandlerInterceptor {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (expectedToken.isBlank()) {
            log.error("웹훅 시크릿 토큰 설정이 없어 {} 요청을 받을 수 없습니다.", request.requestURI)
            throw BusinessException(ErrorCode.WEBHOOK_UNAUTHORIZED)
        }
        val actual = request.getHeader(TOKEN_HEADER).orEmpty()
        if (!MessageDigest.isEqual(expectedToken.toByteArray(), actual.toByteArray())) {
            throw BusinessException(ErrorCode.WEBHOOK_UNAUTHORIZED)
        }
        return true
    }

    companion object {
        const val TOKEN_HEADER = "X-GSCode-Webhook-Token"
    }
}

/** 보내는 시스템마다 다른 토큰을 씁니다. 한쪽 토큰이 새도 다른 쪽 웹훅은 보낼 수 없습니다. */
@Configuration(proxyBeanMethods = false)
class WebhookConfiguration(
    private val jenkins: JenkinsProperties,
    private val argoCd: ArgoCdProperties,
) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry
            .addInterceptor(
                WebhookTokenInterceptor(jenkins.webhookToken),
            ).addPathPatterns("/api/v1/webhooks/jenkins", "/api/v1/webhooks/thumbnails", "/api/v1/webhooks/security-scans")
        registry.addInterceptor(WebhookTokenInterceptor(argoCd.webhookToken)).addPathPatterns("/api/v1/webhooks/argocd")
    }
}
