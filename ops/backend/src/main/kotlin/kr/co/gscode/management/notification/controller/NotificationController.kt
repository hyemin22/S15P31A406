package kr.co.gscode.management.notification.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.notification.dto.NotificationPageResponse
import kr.co.gscode.management.notification.dto.TestChannel
import kr.co.gscode.management.notification.dto.TestNotificationResponse
import kr.co.gscode.management.notification.service.NotificationService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "알림", description = "플랫폼 알림 조회·읽음 처리와 채널 연동 확인")
@RestController
@RequestMapping("/api/v1")
class NotificationController(
    private val notificationService: NotificationService,
) {
    @Operation(summary = "NOTI-01 내 알림 목록", description = "권한: 로그인. 최신순. `unreadCount`는 필터와 상관없이 읽지 않은 알림 수입니다.")
    @GetMapping("/notifications")
    fun getMyNotifications(
        @RequestParam(defaultValue = "false") unreadOnly: Boolean,
        @RequestParam(defaultValue = "1") @Min(1) @Max(PageResponse.MAX_PAGE) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): NotificationPageResponse = notificationService.getMyNotifications(unreadOnly, page, size)

    @Operation(summary = "NOTI-02 알림 읽음 처리", description = "권한: 로그인(자기 알림). 내 알림이 아니거나 없으면 404 ERR-NOTI-01.")
    @PatchMapping("/notifications/{notificationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun markRead(
        @PathVariable notificationId: Long,
    ) = notificationService.markRead(notificationId)

    @Operation(summary = "NOTI-03 알림 전체 읽음", description = "권한: 로그인.")
    @PatchMapping("/notifications/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun markAllRead() = notificationService.markAllRead()

    @Operation(
        summary = "NOTI-04 테스트 알림 발송",
        description =
            "권한: 관리자. 플랫폼 알림과 Teams 게시·Outlook 메일을 보내고 받는 사람과 채널별 결과(SENT·FAILED·DISABLED)를 돌려줍니다. " +
                "`memberId`를 주면 그 회원의 알림함·메일로 보내고(Teams는 본문의 받는 사람 이름만 바뀜), 생략하면 나에게 보냅니다. " +
                "없는 회원·퇴사자는 400 ERR-COMMON-01(fields: memberId). " +
                "`channel`(PLATFORM·TEAMS·OUTLOOK)을 주면 그 채널만 보내고, Teams·Outlook만 보내면 플랫폼 알림은 남기지 않습니다. 외부 채널은 재시도 없이 한 번 부릅니다.",
    )
    @PostMapping("/admin/notifications/test")
    fun sendTest(
        @RequestParam(required = false) channel: TestChannel?,
        @RequestParam(required = false) memberId: Long?,
    ): ApiResponse<TestNotificationResponse> = ApiResponse(notificationService.sendTest(channel, memberId))
}
