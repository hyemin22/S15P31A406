package kr.co.gscode.management.metrics.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.domain.AppLogLevelFilter
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.AppLogsResponse
import kr.co.gscode.management.metrics.service.AppLogsService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "앱 로그(내부)", description = "배포 플랫폼이 부르는 내부 API")
@RestController
@RequestMapping("/internal/v1/apps")
class InternalAppLogsController(
    private val appLogsService: AppLogsService,
) {
    @Operation(
        summary = "INT-06 앱 로그",
        description =
            "배포 플랫폼 내부 호출 JWT(aud gscode-ops-internal, scope ops:internal)이고 등록한 토큰과 같아야 하며, 그 밖에는 모두 401입니다. " +
                "그 환경 이미지(digest)의 FE·BE 로그를 최신순 limit줄(1~200, 기본 100)과 중요도별 건수로 줍니다. " +
                "range는 1h·24h·7d(기본 24h), level은 ERROR·WARN·INFO·ALL(고른 중요도 이상, 기본 ERROR). " +
                "원문은 가리지 않습니다. 배포 없는 환경·허용값 밖은 400 ERR-COMMON-01, 앱이 없으면 404 ERR-PROJ-01, " +
                "Loki 주소가 없으면 503 ERR-LOG-03, Loki 실패는 502 ERR-COMMON-07.",
    )
    @GetMapping("/{projectId}/logs")
    fun logs(
        @PathVariable projectId: Long,
        @RequestParam env: AppEnv,
        @RequestParam(defaultValue = "24h") range: String,
        @RequestParam(defaultValue = "ERROR") level: AppLogLevelFilter,
        @RequestParam(defaultValue = "100") limit: Int,
    ): ApiResponse<AppLogsResponse> {
        val metricsRange =
            MetricsRange.fromParam(range)
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("range", "1h, 24h, 7d 중 하나")))
        if (limit !in 1..AppLogsService.MAX_LIMIT) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("limit", "1~${AppLogsService.MAX_LIMIT}")))
        }
        return ApiResponse(appLogsService.logs(projectId, env, metricsRange, level, limit))
    }
}
