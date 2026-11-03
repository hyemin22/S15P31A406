package kr.co.gscode.management.lifecycle.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.lifecycle.dto.OperationStartedResponse
import kr.co.gscode.management.lifecycle.dto.OwnerStopRequest
import kr.co.gscode.management.lifecycle.service.LifecycleActionService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "정리(내부)", description = "배포 플랫폼이 부르는 내부 API")
@RestController
@RequestMapping("/internal/v1/apps")
class InternalLifecycleController(
    private val lifecycleActionService: LifecycleActionService,
) {
    @Operation(
        summary = "INT-14 담당자 운영 중지",
        description =
            "배포 플랫폼 내부 호출 JWT(aud gscode-ops-internal, scope ops:internal)이고 등록한 토큰과 같아야 하며, 그 밖에는 모두 401입니다. " +
                "배포 플랫폼(PROJ-16)이 담당 현업자인지 확인한 뒤 부릅니다. 관리자 수동 중지(OPS-06)와 같은 중지 절차를 actorId를 수행자로 시작하고 202로 응답합니다. " +
                "운영 중(OPERATING)이 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01, 앱이 없으면 404 ERR-PROJ-01, actorId·reason이 없거나 사유가 500자를 넘으면 400 ERR-COMMON-01.",
    )
    @PostMapping("/{projectId}/stop")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun stop(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: OwnerStopRequest,
    ): ApiResponse<OperationStartedResponse> =
        ApiResponse(lifecycleActionService.stopByOwner(projectId, checkNotNull(request.actorId), checkNotNull(request.reason)))
}
