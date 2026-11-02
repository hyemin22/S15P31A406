package kr.co.gscode.management.service.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.health.domain.HealthState
import kr.co.gscode.management.service.domain.ServiceFilter
import kr.co.gscode.management.service.domain.ServiceSort
import kr.co.gscode.management.service.dto.ChangeOwnerRequest
import kr.co.gscode.management.service.dto.ChangeOwnerResponse
import kr.co.gscode.management.service.dto.ServiceDetailResponse
import kr.co.gscode.management.service.dto.ServiceListItem
import kr.co.gscode.management.service.dto.ServiceSummaryResponse
import kr.co.gscode.management.service.service.ServiceOwnerService
import kr.co.gscode.management.service.service.ServiceQueryService
import kr.co.gscode.management.service.service.ServiceResourceUsageService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "운영 현황", description = "운영 현황 요약, 앱 목록, 앱 상세, 담당 현업자 변경")
@RestController
@RequestMapping("/api/v1/admin/services")
class ServiceController(
    private val serviceQueryService: ServiceQueryService,
    private val serviceOwnerService: ServiceOwnerService,
    private val serviceResourceUsageService: ServiceResourceUsageService,
) {
    @Operation(
        summary = "OPS-09 운영 현황 요약",
        description =
            "권한: 관리자. 카드 숫자는 모두 앱 개수입니다. 장애는 가동(미접속 포함) 앱 중 앱 단위 헬스가 UNHEALTHY인 앱 수이고, " +
                "lifecycleHalted는 최근 30일에 수집 공백일이 있어 자동 정리를 건너뛰는지입니다(공백일 조회 실패면 null).",
    )
    @GetMapping("/summary")
    fun summary(): ApiResponse<ServiceSummaryResponse> = ApiResponse(serviceQueryService.summary())

    @Operation(
        summary = "OPS-01 앱 목록",
        description =
            "권한: 관리자. 필터는 AND이고 status·type은 쉼표로 여러 개. 기본은 DISPOSED 제외. " +
                "sort는 lastAccessedAt(오래된 순, 없으면 맨 앞, 기본) 또는 name. department는 담당 회원의 저장된 부서로 거릅니다. " +
                "keyword는 앱 이름이나 담당자 이름·사번의 일부로 찾습니다(대소문자 무시). " +
                "환경별 cpuPercent·memoryPercent는 5분 평균의 pod 하나 상한 대비 %이고, 정적 앱·STOPPED 이후·지표나 상한이 없거나 " +
                "Prometheus·배포 플랫폼 조회가 실패하면 null입니다(목록은 200).",
    )
    @GetMapping
    fun list(
        @RequestParam(required = false) status: List<AppStatus>?,
        @RequestParam(required = false) type: List<AppType>?,
        @RequestParam(required = false) reviewing: Boolean?,
        @RequestParam(required = false) inactive: Boolean?,
        @RequestParam(required = false) health: HealthState?,
        @RequestParam(required = false) ownerId: Long?,
        @RequestParam(required = false) department: String?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(defaultValue = "lastAccessedAt") sort: String,
        @RequestParam(defaultValue = "1") @Min(1) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): PageResponse<ServiceListItem> {
        val filter =
            ServiceFilter(
                statuses = status?.toSet(),
                types = type?.toSet(),
                reviewing = reviewing,
                inactive = inactive,
                health = health,
                ownerId = ownerId,
                keyword = keyword,
                sort =
                    ServiceSort.fromParam(sort)
                        ?: throw BusinessException(
                            ErrorCode.INVALID_REQUEST,
                            listOf(ErrorResponse.FieldError("sort", "lastAccessedAt 또는 name")),
                        ),
            )
        // 사용률은 목록 조회 트랜잭션이 끝난 뒤 채워, 외부 시스템을 기다리는 동안 DB 연결을 잡지 않습니다.
        return serviceResourceUsageService.fill(serviceQueryService.list(filter, department, page, size))
    }

    @Operation(
        summary = "OPS-10 앱 상세",
        description =
            "권한: 관리자. 환경 패널은 배포가 있는 환경을 PROD, DEV 순으로 주고, lastDeployedAt은 배포 플랫폼에서 받으며 " +
                "설정이 없거나 실패하면 null입니다(상세는 200). " +
                "allowedActions는 상태·진행 중 작업·요청자 역할을 반영하고 승인자는 항상 빈 배열입니다. 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/{projectId}")
    fun detail(
        @PathVariable projectId: Long,
    ): ApiResponse<ServiceDetailResponse> = ApiResponse(serviceQueryService.detail(projectId))

    @Operation(
        summary = "OPS-12 담당 현업자 변경",
        description =
            "권한: 관리자. 가동 상태(DEVELOPING·OPERATING)이고 진행 중 작업이 없는 앱만 바꿉니다. 배포 플랫폼 PROJ-06으로 담당자를 바꾸고 " +
                "OWNER_CHANGED를 기록한 뒤 이전·새 담당자에게 알립니다. 없는 회원·퇴사자·지금 담당자는 400 ERR-COMMON-01(fields: ownerId), " +
                "중단 이후·진행 중 작업은 409 ERR-SVC-01, PROJ-06 실패는 502 ERR-COMMON-07(담당자는 그대로), 앱이 없으면 404 ERR-PROJ-01.",
    )
    @PatchMapping("/{projectId}/owner")
    fun changeOwner(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: ChangeOwnerRequest,
    ): ApiResponse<ChangeOwnerResponse> = ApiResponse(serviceOwnerService.changeOwner(projectId, checkNotNull(request.ownerId)))
}
