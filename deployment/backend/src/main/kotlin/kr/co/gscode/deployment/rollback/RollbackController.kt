package kr.co.gscode.deployment.rollback

import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 공개 버전 목록(DEP-12)과 롤백(DEP-13)입니다. 롤백은 끝까지 기다리지 않으므로 202 Accepted로 응답하고, 진행 상황은 DEP-12로 봅니다. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}")
@McpExcluded(
    "롤백하면 그 버전이 교체된 뒤 들어온 앱 데이터가 사라질 수 있어, 버전을 고르고 확인하는 일은 포털 앱 상세의 확인 창에서만 받습니다(ADR 0035 6절). " +
        "버전 목록은 그 화면 전용입니다.",
)
class RollbackController(
    private val rollbackService: RollbackService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DEP-12 버전 목록. 되돌릴 수 있는 이전 승인 버전과 가장 최근 롤백을 줍니다. */
    @GetMapping("/versions")
    fun versions(
        @PathVariable projectId: Long,
    ): ApiResponse<RollbackVersionsResponse> = ApiResponse(rollbackService.versions(currentMemberProvider.currentMemberId(), projectId))

    /** DEP-13 롤백. 공개 주소를 이전에 승인된 버전으로 되돌립니다. */
    @PostMapping("/rollback")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun rollback(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: RollbackRequest,
    ): ApiResponse<RollbackResponse> =
        ApiResponse(rollbackService.start(currentMemberProvider.currentMemberId(), projectId, checkNotNull(request.targetVersion)))
}
