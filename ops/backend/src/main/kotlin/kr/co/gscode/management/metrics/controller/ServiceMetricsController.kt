package kr.co.gscode.management.metrics.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.ServiceMetricsResponse
import kr.co.gscode.management.metrics.service.ServiceMetricsService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "성능 지표", description = "Prometheus 지표 조회")
@RestController
@RequestMapping("/api/v1")
class ServiceMetricsController(
    private val serviceMetricsService: ServiceMetricsService,
) {
    @Operation(
        summary = "OPS-03 성능 지표",
        description =
            "권한: 관리자, 승인자. 백엔드가 있는 앱(FE_BE·FE_BE_DB)의 배포가 있는 환경만 조회합니다. range는 1h·24h·7d(기본 24h, " +
                "점 간격 1분·5분·30분). 점은 range만큼 전부터 조회한 순간까지이고 마지막 점이 지금 값입니다. " +
                "TPS·평균 응답 시간(ms)·CPU(millicore)·JVM 메모리(MiB)이고 데이터 없는 구간은 null, " +
                "limits(pod 하나의 상한)는 배포 플랫폼에서 받으며 설정이 없거나 실패하면 null입니다. " +
                "정적 앱·배포 없는 환경·허용값 밖은 400 ERR-COMMON-01, Prometheus 실패는 502 ERR-COMMON-07.",
    )
    @GetMapping("/services/{projectId}/metrics")
    fun metrics(
        @PathVariable projectId: Long,
        @RequestParam env: AppEnv,
        @RequestParam(defaultValue = "24h") range: String,
    ): ApiResponse<ServiceMetricsResponse> {
        val metricsRange =
            MetricsRange.fromParam(range)
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("range", "1h, 24h, 7d 중 하나")))
        return ApiResponse(serviceMetricsService.metrics(projectId, env, metricsRange))
    }
}
