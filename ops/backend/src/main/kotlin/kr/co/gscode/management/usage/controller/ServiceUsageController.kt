package kr.co.gscode.management.usage.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.usage.domain.UsageRange
import kr.co.gscode.management.usage.dto.ServiceUsageResponse
import kr.co.gscode.management.usage.service.ServiceUsageService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "활용도", description = "접속 기록 테이블에서 계산한 사용자 수")
@RestController
@RequestMapping("/api/v1")
class ServiceUsageController(
    private val serviceUsageService: ServiceUsageService,
) {
    @Operation(
        summary = "OPS-05 활용도",
        description =
            "권한: 관리자, 승인자. range는 7d·30d·90d(기본 30d)이고 오늘(KST)을 포함합니다. env를 생략하면 DEV·PROD 합산입니다. " +
                "관리자·승인자의 접속은 뺍니다. days는 접속이 없는 날도 0으로 채우고, totalUsers는 기간 안의 서로 다른 사용자 수입니다. " +
                "lastAccessedAt은 기간과 상관없는 마지막 접속입니다. 허용값 밖은 400 ERR-COMMON-01, 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/services/{projectId}/usage")
    fun usage(
        @PathVariable projectId: Long,
        @RequestParam(required = false) env: AppEnv?,
        @RequestParam(defaultValue = "30d") range: String,
    ): ApiResponse<ServiceUsageResponse> {
        val usageRange =
            UsageRange.fromParam(range)
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("range", "7d, 30d, 90d 중 하나")))
        return ApiResponse(serviceUsageService.usage(projectId, env, usageRange))
    }
}
