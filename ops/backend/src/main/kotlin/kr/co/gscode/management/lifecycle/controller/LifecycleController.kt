package kr.co.gscode.management.lifecycle.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.dto.DevReleaseRevertResponse
import kr.co.gscode.management.lifecycle.dto.ExtendResponse
import kr.co.gscode.management.lifecycle.dto.ExtensionResponse
import kr.co.gscode.management.lifecycle.dto.LifecycleEventItem
import kr.co.gscode.management.lifecycle.dto.LifecycleListItem
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.lifecycle.dto.RestartCheckResponse
import kr.co.gscode.management.lifecycle.dto.StopRequest
import kr.co.gscode.management.lifecycle.service.ExtensionService
import kr.co.gscode.management.lifecycle.service.LifecycleActionService
import kr.co.gscode.management.lifecycle.service.LifecycleQueryService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "정리", description = "정리(Lifecycle): 정리 현황, 처리 이력, 중단·복구·영구 삭제 작업, 사용 기간 연장. 화면 이름은 STOPPED=중단, DISPOSED=삭제, INACTIVE=미접속")
@RestController
@RequestMapping("/api/v1")
class LifecycleController(
    private val lifecycleQueryService: LifecycleQueryService,
    private val lifecycleActionService: LifecycleActionService,
    private val extensionService: ExtensionService,
) {
    @Operation(summary = "LC-03 앱 영구 삭제", description = "권한: 관리자. 중단 앱의 저장소와 전용 리소스를 영구 삭제합니다. 복구할 수 없습니다.")
    @DeleteMapping("/admin/services/{projectId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun delete(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: StopRequest,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.delete(projectId, checkNotNull(request.reason)))

    @Operation(
        summary = "LC-01 정리 현황",
        description =
            "권한: 관리자. `stage`는 INACTIVE·STOPPED·DISPOSED(기본 INACTIVE). STOPPED는 정리 2단계 전에 보관된 앱(ARCHIVED)도 함께 줍니다. " +
                "남은 일수 적은 순(알림 전이면 뒤), 비활성(DISPOSED)은 비활성일 최신순. 미접속(INACTIVE)인데 알림 전이면 notifiedOn·nextStageOn·daysLeft가 null입니다.",
    )
    @GetMapping("/admin/services/lifecycle")
    fun list(
        @RequestParam(defaultValue = "INACTIVE") stage: Stage,
        @RequestParam(defaultValue = "1") @Min(1) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): PageResponse<LifecycleListItem> = lifecycleQueryService.list(stage, page, size)

    @Operation(
        summary = "OPS-11 처리 이력",
        description = "권한: 관리자. 최신순. 시스템이 남긴 기록은 actor가 null입니다. 앱이 없으면 404 ERR-PROJ-01.",
    )
    @GetMapping("/admin/services/{projectId}/events")
    fun events(
        @PathVariable projectId: Long,
        @RequestParam(defaultValue = "1") @Min(1) @Max(PageResponse.MAX_PAGE) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): PageResponse<LifecycleEventItem> = lifecycleQueryService.events(projectId, page, size)

    @Operation(
        summary = "OPS-06 수동 중단",
        description =
            "권한: 관리자. 중단 시작을 기록하고 202로 응답합니다. 진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. " +
                "심사 중이면 공개 심사 요청이 자동 취소됩니다. 가동 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/services/{projectId}/stop")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun stop(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: StopRequest,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.stop(projectId, checkNotNull(request.reason)))

    @Operation(
        summary = "OPS-07 중단 복구",
        description =
            "권한: 관리자. 중단된 앱의 DB 복원과 실행 재개를 시작하고 202로 응답합니다. 진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. " +
                "DB 복원 후 실행을 재개하며, 기동 제한은 실행 재개 시점부터 계산합니다. 중단(STOPPED) 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/services/{projectId}/restart")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restart(
        @PathVariable projectId: Long,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.restart(projectId))

    @Operation(
        summary = "OPS-20 재시작 전 점검 조회",
        description =
            "권한: 관리자. 중단된 앱을 재시작하면 띄울 수 없는 환경과 이유·할 일을 줍니다(배포 플랫폼 INT-07, S15P31A406-399). " +
                "ready가 false면 서비스 상세의 복구 버튼을 막습니다. 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시켜야 ready입니다. " +
                "앱이 없으면 404 ERR-PROJ-01, 배포 플랫폼에 묻지 못하면 502 ERR-COMMON-07.",
    )
    @GetMapping("/admin/services/{projectId}/restart-check")
    fun restartCheck(
        @PathVariable projectId: Long,
    ): ApiResponse<RestartCheckResponse> = ApiResponse(lifecycleActionService.restartCheck(projectId))

    @Operation(
        summary = "OPS-21 실패한 release 정리",
        description =
            "권한: 관리자. 확인용 주소가 실패한 확인용 배포의 release를 가리키면 배포 정의를 마지막으로 정상 기동한 release로 되돌립니다" +
                "(배포 플랫폼 INT-13, S15P31A406-399). 바로 끝나는 요청(200)입니다. 이미 정상 release를 가리키거나, 정상 release·테스트 DB가 없거나, " +
                "정리 작업·공개 심사·확인용 배포가 진행 중이면 409 ERR-SVC-04(fields에 배포 플랫폼 오류 코드와 이유). " +
                "앱이 없으면 404 ERR-PROJ-01, 배포 플랫폼에 묻지 못하면 502 ERR-COMMON-07.",
    )
    @PostMapping("/admin/services/{projectId}/dev-release/revert")
    fun revertDevRelease(
        @PathVariable projectId: Long,
    ): ApiResponse<DevReleaseRevertResponse> = ApiResponse(lifecycleActionService.revertDevRelease(projectId))

    @Operation(
        summary = "LC-04 백업 복구",
        description =
            "권한: 관리자. 비활성(DISPOSED) 앱의 백업 복구 시작을 기록하고 202로 응답합니다. 진행·결과는 상세의 currentOperation·lastOperation으로 확인합니다. " +
                "마지막 비활성화 때 만든 백업으로 앱 데이터를 되살리고 중단(STOPPED) 상태가 되며, 재시작(OPS-07)하면 다시 쓸 수 있습니다. " +
                "정리 배치가 비활성화한 앱이 아니거나, 백업 삭제일(nextStageOn)이 됐거나, 진행 중 작업이 있으면 409 ERR-SVC-01.",
    )
    @PostMapping("/admin/services/{projectId}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restore(
        @PathVariable projectId: Long,
    ): ApiResponse<OperationStartedResponse> = ApiResponse(lifecycleActionService.restore(projectId))

    @Operation(
        summary = "LC-02 사용 기간 연장",
        description =
            "권한: 담당자(자기 앱이 미접속일 때), 관리자(가동 중인 모든 앱). 사용 기한을 지금부터 90일로 바꾸고 EXTENDED를 기록한 뒤 담당자에게 알립니다. " +
                "가동 상태가 아니거나 진행 중 작업(자동 중단 포함)이 있으면 409 ERR-SVC-01, 담당자인데 미접속이 아니면 409 ERR-SVC-02, " +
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
                "blockedReason: null(연장 가능)·NOT_INACTIVE(담당자인데 미접속 아님)·STOPPING(중단 진행 중)·STOPPED(중단·비활성, 지난 보관 포함)·OTHER_OPERATION.",
    )
    @GetMapping("/services/{projectId}/extension")
    fun extension(
        @PathVariable projectId: Long,
    ): ApiResponse<ExtensionResponse> = ApiResponse(extensionService.extension(projectId))
}
