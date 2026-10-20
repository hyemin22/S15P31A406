package kr.co.gscode.deployment.publish.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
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
    @GetMapping
    fun get(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(publishRequestService.get(publishRequestId))
    }

    /** DEP-05 공개 배포 요청 취소 */
    @PostMapping("/cancel")
    fun cancel(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> =
        ApiResponse(publishRequestService.cancel(currentMemberProvider.currentMemberId(), publishRequestId))
}
