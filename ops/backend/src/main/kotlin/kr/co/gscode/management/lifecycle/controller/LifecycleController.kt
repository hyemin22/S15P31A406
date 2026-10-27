package kr.co.gscode.management.lifecycle.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.dto.ExtendResponse
import kr.co.gscode.management.lifecycle.dto.ExtensionResponse
import kr.co.gscode.management.lifecycle.dto.LifecycleActionRequest
import kr.co.gscode.management.lifecycle.dto.LifecycleEventItem
import kr.co.gscode.management.lifecycle.dto.LifecycleListItem
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.lifecycle.dto.StopRequest
import kr.co.gscode.management.lifecycle.service.ExtensionService
import kr.co.gscode.management.lifecycle.service.LifecycleActionService
import kr.co.gscode.management.lifecycle.service.LifecycleQueryService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "정리", description = "비활성 서비스 정리(Lifecycle): 정리 현황, 처리 이력, 중지·재시작·보관·복구 등 작업, 사용 기간 연장")
@RestController
@RequestMapping("/api/v1")
class LifecycleController(
    private val lifecycleQueryService: LifecycleQueryService,
    private val lifecycleActionService: LifecycleActionService,
    private val extensionService: ExtensionService,
) {
    @Operation(
        summary = "LC-01 정리 현황",
        description =
            "권한: 관리자, 승인자. `stage`는 INACTIVE·STOPPED·ARCHIVED·DISPOSED(기본 INACTIVE). " +
                "남은 일수 적은 순(알림 전이면 뒤), 폐기는 폐기일 최신순. 비활성인데 알림 전이면 notifiedOn·nextStageOn·daysLeft가 null입니다.",
    )
    @GetMapping("/admin/services/lifecycle")
    fun list(
        @RequestParam(defaultValue = "INACTIVE") stage: Stage,
        @RequestParam(defaultValue = "1") @Min(1) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): PageResponse<LifecycleListItem> = lifecycleQueryService.list(stage, page, size)

    @Operation(
        summary = "OPS-11 처리 이력",
        description = "권한: 관리자, 승인자. 최신순. 시스템이 남긴 기록은 actor가 null입니다. 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/admin/services/{projectId}/events")
    fun events(
        @PathVariable projectId: Long,
        @RequestParam(defaultValue = "1") @Min(1) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): PageResponse<LifecycleEventItem> = lifecycleQueryService.events(projectId, page, size)

    @Operation(
        summary = "OPS-06 수동 중지",
        description =
            "권한: 관리자. 중지 시작을 기록하고 202로 응답합니다. 진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. " +
                "심사 중이면 공개 심사 요청이 자동 취소됩니다. 가동 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/services/{projectId}/stop")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun stop(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: StopRequest,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.stop(projectId, checkNotNull(request.reason)))

    @Operation(
        summary = "OPS-07 재시작",
        description =
            "권한: 관리자. 중지된 앱의 재시작 시작을 기록하고 202로 응답합니다. 진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. " +
                "기동 확인을 포함해 완료까지 최대 약 5분 40초 걸립니다. 중지(STOPPED) 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/services/{projectId}/restart")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restart(
        @PathVariable projectId: Long,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.restart(projectId))

    @Operation(
        summary = "LC-03 수동 보관",
        description =
            "권한: 관리자. 중지된 앱의 보관 시작을 기록하고 202로 응답합니다. 실행 자원을 비우고 데이터·설정·이미지는 폐기 전까지 남깁니다. " +
                "action은 ARCHIVE만 받습니다(STOP·DISPOSE 등은 400 ERR-COMMON-01). " +
                "중지(STOPPED) 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/admin/services/{projectId}/lifecycle")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun archive(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: LifecycleActionRequest,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.archive(projectId, checkNotNull(request.reason)))

    @Operation(
        summary = "LC-04 보관 복구",
        description =
            "권한: 관리자. 보관된 앱의 복구 시작을 기록하고 202로 응답합니다. 보존된 산출물·설정으로 재배포하고 기동을 확인한 뒤 서빙을 재개합니다. " +
                "진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. 보관(ARCHIVED) 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/admin/services/{projectId}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restore(
        @PathVariable projectId: Long,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.restore(projectId))

    @Operation(
        summary = "LC-02 사용 기간 연장",
        description =
            "권한: 담당자(자기 앱이 비활성일 때), 관리자(가동 중인 모든 앱). 사용 기한을 지금부터 90일로 바꾸고 EXTENDED를 기록한 뒤 담당자에게 알립니다. " +
                "가동 상태가 아니거나 진행 중 작업(자동 중지 포함)이 있으면 409 ERR-SVC-01, 담당자인데 비활성이 아니면 409 ERR-SVC-02, " +
                "담당자·관리자가 아니면 403 ERR-COMMON-03.",
    )
    @PostMapping("/services/{projectId}/extend")
    fun extend(
        @PathVariable projectId: Long,
    ): ApiResponse<ExtendResponse> = ApiResponse(extensionService.extend(projectId))

    @Operation(
        summary = "LC-05 연장 화면 조회",
        description =
            "권한: 담당자, 관리자. 알림 링크로 연 연장 화면이 버튼과 안내 문구를 고르는 데 씁니다. " +
                "blockedReason: null(연장 가능)·NOT_INACTIVE(담당자인데 비활성 아님)·STOPPING(중지 진행 중)·STOPPED(중지·보관·폐기)·OTHER_OPERATION.",
    )
    @GetMapping("/services/{projectId}/extension")
    fun extension(
        @PathVariable projectId: Long,
    ): ApiResponse<ExtensionResponse> = ApiResponse(extensionService.extension(projectId))
}
