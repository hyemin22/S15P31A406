package kr.co.gscode.deployment.webhook.controller

import jakarta.validation.Valid
import kr.co.gscode.deployment.webhook.dto.JenkinsWebhookRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 외부 시스템이 호출하는 웹훅입니다. 플랫폼 JWT 대신 시크릿 토큰 헤더로 인증합니다([WebhookTokenInterceptor][kr.co.gscode.deployment.webhook.WebhookTokenInterceptor]). */
@RestController
@RequestMapping("/api/v1/webhooks")
class WebhookController {
    private val log = LoggerFactory.getLogger(javaClass)

    /** HOOK-01 Jenkins 웹훅 수신. 지금은 파이프라인 완료 결과를 기록만 합니다. */
    @PostMapping("/jenkins")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun jenkins(
        @Valid @RequestBody request: JenkinsWebhookRequest,
    ) {
        log.info(
            "Jenkins 파이프라인 완료 requestId={} projectId={} result={} buildNumber={} durationMs={} buildUrl={}",
            request.requestId,
            request.projectId,
            request.result,
            request.buildNumber,
            request.durationMs,
            request.buildUrl,
        )
    }
}
