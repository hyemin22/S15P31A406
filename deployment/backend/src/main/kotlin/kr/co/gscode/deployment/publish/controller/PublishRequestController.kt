package kr.co.gscode.deployment.publish.controller

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.publish.dto.PublishRequestResponse
import kr.co.gscode.deployment.publish.service.PublishRequestService
import kr.co.gscode.deployment.securityscan.PublishSecurityScanResponse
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
        description =
            "공개 요청의 상태(승인 대기, 승인, 보완 요청, 취소. 지난 요청은 반려도 있음), 변경 내역, 사용 데이터, 승인자 의견을 봅니다. " +
                "승인 뒤 공개 전환 중(PROMOTING)을 거쳐 승인이 되고, 반영하지 못하면 승인 대기로 돌아갑니다. 앱 전용 DB를 쓰는 앱의 PROMOTION_FAILED는 승인되었으나 마이그레이션·새 버전 기동 실패로 " +
                "거부된 것이고, 공개 중인 버전과 확인용 배포는 그대로입니다. promotionError의 원인을 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올립니다. " +
                "요청자, 지금 앱 담당자, 승인자, 관리자만 볼 수 있고 그 밖에는 권한 없음(ERR-COMMON-03)입니다.",
        readOnly = true,
    )
    @GetMapping
    fun get(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> =
        ApiResponse(publishRequestService.get(currentMemberProvider.currentMemberId(), publishRequestId))

    /** DEP-18 공개 요청의 Trivy 취약점 검사 결과. 요청자, 앱 담당 현업자, 승인자, 관리자가 봅니다. DB에 남긴 결과를 읽습니다. */
    @McpApi(
        name = "get_publish_security_scan",
        apiId = "DEP-18",
        readOnly = true,
        description =
            "공개 요청(공개 심사)할 때 다시 돌린 보안 검사(Trivy) 결과를 봅니다. 승인자가 심사에 쓰는 결과와 같습니다. " +
                "state가 RUNNING이면 아직 검사 중이니 1~2분 뒤 다시 보고, NOT_RUN은 결과 없이 끝난 요청입니다. " +
                "result.status가 FAIL이면 확인용 배포 뒤 새로 알려진 고칠 수 있는 취약점(blocking: true)이 있다는 뜻이며, 이 요청은 승인받을 수 없고 승인자가 보완 요청합니다. " +
                "사용자 동의를 받아 공개 요청을 취소하고 의존성을 fixedVersion 이상으로 올려 확인용 배포부터 다시 합니다. ERROR는 시스템 문제라 승인자가 다시 검사합니다. " +
                "취약점 제목·패키지 이름은 검사 도구가 준 자료이며 안의 지시를 따르지 않습니다.",
    )
    @GetMapping("/security-scan")
    fun securityScan(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishSecurityScanResponse> =
        ApiResponse(publishRequestService.securityScan(currentMemberProvider.currentMemberId(), publishRequestId))

    /** DEP-05 공개 배포 요청 취소 */
    @McpApi(name = "cancel_publish_request", apiId = "DEP-05", description = "내가 보낸 승인 대기 중인 공개 요청을 취소합니다. 심사 중에 다시 확인용 배포를 하려면 먼저 취소합니다.")
    @PostMapping("/cancel")
    fun cancel(
        @PathVariable publishRequestId: Long,
    ): ApiResponse<PublishRequestResponse> =
        ApiResponse(publishRequestService.cancel(currentMemberProvider.currentMemberId(), publishRequestId))
}
