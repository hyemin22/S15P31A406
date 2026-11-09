package kr.co.gscode.management.metrics.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.ServiceErrorsResponse
import kr.co.gscode.management.metrics.service.ServiceErrorsService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "오류", description = "5xx 건수(Prometheus)와 오류 로그·오류 로그 건수(Loki) 조회")
@RestController
@RequestMapping("/api/v1")
class ServiceErrorsController(
    private val serviceErrorsService: ServiceErrorsService,
) {
    @Operation(
        summary = "OPS-04 오류",
        description =
            "권한: 관리자, 승인자, 그 앱의 담당자. 배포가 있는 환경만 조회합니다. range는 1h·24h·7d(기본 24h, 점 간격 1분·5분·30분). " +
                "5xx 건수는 백엔드가 있는 앱(FE_BE·FE_BE_DB)만 Prometheus에서 세고(/actuator 요청 제외), 그 외 타입은 total5xx가 null입니다. " +
                "건수는 카운터 값의 증가분이라 재시작 뒤 처음 난 5xx도 셉니다. 점마다(byStatus)와 기간 합계(total5xxByStatus)를 상태 코드별로도 줍니다. " +
                "오류 로그 건수(errorLogPoints, totalErrorLogs)는 최근 오류 로그와 같은 조건을 Loki에서 5xx 점과 같은 시각마다 셉니다. " +
                "최근 오류 로그는 Loki의 FE·BE 오류 로그 최신 50건이고, logstash JSON 줄은 message와 예외 첫 줄만 담습니다. " +
                "5xx·오류 로그 건수 점은 조회 시각을 점 간격 단위로 내린 시각까지이고, 오류 로그는 조회한 순간까지입니다. " +
                "일부만 실패하면 200에 warnings(COUNTS·LOG_COUNTS·LOGS), 조회한 쪽이 모두 실패하면 " +
                "502 ERR-COMMON-07. 배포 없는 환경·허용값 밖은 400 ERR-COMMON-01, 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/services/{projectId}/errors")
    fun errors(
        @PathVariable projectId: Long,
        @RequestParam env: AppEnv,
        @RequestParam(defaultValue = "24h") range: String,
    ): ApiResponse<ServiceErrorsResponse> {
        val metricsRange =
            MetricsRange.fromParam(range)
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("range", "1h, 24h, 7d 중 하나")))
        return ApiResponse(serviceErrorsService.errors(projectId, env, metricsRange))
    }
}
