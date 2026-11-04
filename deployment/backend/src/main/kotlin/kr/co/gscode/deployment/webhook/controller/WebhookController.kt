package kr.co.gscode.deployment.webhook.controller

import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import kr.co.gscode.deployment.global.config.OpenApiConfiguration
import kr.co.gscode.deployment.mcp.McpExcluded
import kr.co.gscode.deployment.securityscan.SecurityScanService
import kr.co.gscode.deployment.securityscan.SecurityScanWebhookRequest
import kr.co.gscode.deployment.thumbnail.ThumbnailService
import kr.co.gscode.deployment.webhook.dto.ArgoCdWebhookRequest
import kr.co.gscode.deployment.webhook.dto.JenkinsWebhookRequest
import kr.co.gscode.deployment.webhook.service.ArgoCdWebhookService
import kr.co.gscode.deployment.webhook.service.JenkinsWebhookService
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/** 외부 시스템이 호출하는 웹훅입니다. 플랫폼 JWT 대신 시크릿 토큰 헤더로 인증합니다([WebhookTokenInterceptor][kr.co.gscode.deployment.webhook.WebhookTokenInterceptor]). */
@McpExcluded("Jenkins·Argo CD가 부르는 내부 연동 API입니다(HOOK-01·03·04·05). 플랫폼 토큰 대신 웹훅 토큰으로 인증합니다.")
@RestController
@RequestMapping("/api/v1/webhooks")
@SecurityRequirement(name = OpenApiConfiguration.WEBHOOK_TOKEN)
class WebhookController(
    private val jenkinsWebhookService: JenkinsWebhookService,
    private val argoCdWebhookService: ArgoCdWebhookService,
    private val thumbnailService: ThumbnailService,
    private val securityScanService: SecurityScanService,
) {
    /** HOOK-01 Jenkins 웹훅 수신. 성공한 빌드의 이미지를 앱의 개발 배포 이미지로 기록하고, 최근 확인용 배포 상태를 바꿉니다. */
    @PostMapping("/jenkins")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun jenkins(
        @Valid @RequestBody request: JenkinsWebhookRequest,
    ) {
        jenkinsWebhookService.handle(request)
    }

    /**
     * HOOK-03 썸네일 자동 촬영 결과 수신(S15P31A406-261). Jenkins 촬영 Job(gscode-thumbnail)이 확인용 주소의 첫 화면(JPEG)을 올립니다.
     * 직접 올린 썸네일이 있거나 반영할 수 없는 결과도 204로 받아 Jenkins가 다시 보내지 않게 합니다. 이미지 형식·크기는 PROJ-13과 같습니다.
     */
    @PutMapping("/thumbnails", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun thumbnail(
        @RequestParam projectId: Long,
        @RequestParam requestId: String,
        @RequestPart("file") file: MultipartFile,
    ) {
        thumbnailService.saveCaptured(projectId, requestId, file.bytes)
    }

    /**
     * HOOK-05 공개 요청 보안 검사 결과 수신(ADR 0047 결정 2). Jenkins 보안 검사 Job(gscode-security-scan)이 Trivy 결과를 보냅니다.
     * 먼저 온 결과가 남고, 공개 요청이 없거나 이미 결과가 있으면 바꾸지 않고 204로 받아 Jenkins가 다시 보내지 않게 합니다.
     */
    @PutMapping("/security-scans", consumes = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun securityScan(
        @Valid @RequestBody request: SecurityScanWebhookRequest,
    ) {
        securityScanService.receive(request)
    }

    /** HOOK-04 Argo CD 웹훅 수신. 반영 중인 확인용 배포가 클러스터에 반영됐는지 확인해 성공·실패로 바꿉니다. */
    @PostMapping("/argocd")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun argocd(
        @Valid @RequestBody request: ArgoCdWebhookRequest,
    ) {
        argoCdWebhookService.handle(request)
    }
}
