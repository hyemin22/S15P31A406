package kr.co.gscode.deployment.webhook.controller

import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import kr.co.gscode.deployment.global.config.OpenApiConfiguration
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.deployment.webhook.dto.JenkinsWebhookRequest
import kr.co.gscode.deployment.webhook.service.JenkinsWebhookService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 외부 시스템이 호출하는 웹훅입니다. 플랫폼 JWT 대신 시크릿 토큰 헤더로 인증합니다([WebhookTokenInterceptor][kr.co.gscode.deployment.webhook.WebhookTokenInterceptor]). */
@McpExcluded("Jenkins가 부르는 내부 연동 API입니다(HOOK-01). 플랫폼 토큰 대신 웹훅 토큰으로 인증합니다.")
@RestController
@RequestMapping("/api/v1/webhooks")
@SecurityRequirement(name = OpenApiConfiguration.WEBHOOK_TOKEN)
class WebhookController(
    private val jenkinsWebhookService: JenkinsWebhookService,
) {
    /** HOOK-01 Jenkins 웹훅 수신. 성공한 빌드의 이미지를 앱의 개발 배포 이미지로 기록합니다. */
    @PostMapping("/jenkins")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun jenkins(
        @Valid @RequestBody request: JenkinsWebhookRequest,
    ) {
        jenkinsWebhookService.handle(request)
    }
}
