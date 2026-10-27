package kr.co.gscode.deployment.publish.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.publish.dto.PublishRequestResponse
import kr.co.gscode.deployment.publish.service.PublishRequestService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 공개 배포 요청입니다. 요청 생성은 프로젝트 아래(DEP-02, ProjectDeploymentController)에 있습니다. */
@RestController
@RequestMapping("/api/v1/publish-requests/{publishRequestId}")
class PublishRequestController(
    private val publishRequestService: PublishRequestService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** DEP-14 공개 배포 요청 상세 */
    @McpApi(
        name = "get_publish_request",
        apiId = "DEP-14",
        description = "공개 요청의 상태(승인 대기, 승인, 보완 요청, 취소. 지난 요청은 반려도 있음), 변경 내역, 사용 데이터, 승인자 의견을 봅니다.",
        readOnly = true,
    )
    @GetMapping
    fun get(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(publishRequestService.get(publishRequestId))
    }

    /** DEP-05 공개 배포 요청 취소 */
    @McpApi(name = "cancel_publish_request", apiId = "DEP-05", description = "내가 보낸 승인 대기 중인 공개 요청을 취소합니다. 심사 중에 다시 확인용 배포를 하려면 먼저 취소합니다.")
    @PostMapping("/cancel")
    fun cancel(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> =
        ApiResponse(publishRequestService.cancel(currentMemberProvider.currentMemberId(), publishRequestId))
}
