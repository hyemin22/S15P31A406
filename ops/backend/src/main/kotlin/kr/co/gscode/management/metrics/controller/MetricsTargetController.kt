package kr.co.gscode.management.metrics.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.metrics.dto.MetricsTargetGroup
import kr.co.gscode.management.metrics.service.MetricsTargetService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@Tag(name = "지표 수집(내부)", description = "Prometheus가 부르는 내부 API")
@RestController
@RequestMapping("/internal/v1/metrics")
class MetricsTargetController(
    private val metricsTargetService: MetricsTargetService,
) {
    @Operation(
        summary = "지표 수집 대상 목록",
        description =
            "Prometheus http_sd_configs 형식이라 data로 감싸지 않습니다. 계측 전용 JWT(aud gscode-ops-metrics, " +
                "scope metrics:targets:read)이고 등록한 토큰과 같아야 하며, 그 밖에는 모두 401입니다. " +
                "대상은 헬스체크와 같습니다(백엔드가 있는 앱의 배포가 있는 환경, 가동 중이고 진행 중 작업이 없거나 재시작·복구 중).",
    )
    @GetMapping("/targets")
    fun targets(): List<MetricsTargetGroup> = metricsTargetService.targets()
}
