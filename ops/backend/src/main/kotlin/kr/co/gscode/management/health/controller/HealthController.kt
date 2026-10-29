package kr.co.gscode.management.health.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.health.dto.ServiceHealthResponse
import kr.co.gscode.management.health.service.HealthQueryService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@Tag(name = "헬스", description = "헬스체크 결과 조회")
@RestController
@RequestMapping("/api/v1")
class HealthController(
    private val healthQueryService: HealthQueryService,
) {
    @Operation(
        summary = "OPS-02 헬스 조회",
        description =
            "권한: 관리자, 승인자, 그 앱의 담당자. 배포가 있는 환경을 PROD, DEV 순으로 주고, 앱 단위 헬스(appHealth)는 PROD가 있으면 PROD, " +
                "없으면 DEV의 헬스입니다. 정적 앱, 중단 작업 중, STOPPED(중단) 이후(재시작 중 제외)는 NOT_APPLICABLE. 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/services/{projectId}/health")
    fun health(
        @PathVariable projectId: Long,
    ): ApiResponse<ServiceHealthResponse> = ApiResponse(healthQueryService.serviceHealth(projectId))
}
