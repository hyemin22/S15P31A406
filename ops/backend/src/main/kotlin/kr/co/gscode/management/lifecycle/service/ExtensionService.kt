package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.dto.ExtendResponse
import kr.co.gscode.management.lifecycle.dto.ExtensionBlockedReason
import kr.co.gscode.management.lifecycle.dto.ExtensionResponse
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 사용 기간 연장(LC-02)과 연장 화면 조회(LC-05)입니다(기능 명세서 9.3.4).
 * 담당자는 자기 앱이 비활성일 때, 관리자는 가동 중인 모든 앱을 연장할 수 있습니다. 횟수 제한은 없습니다.
 */
@Service
class ExtensionService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val appOperationLock: AppOperationLock,
    private val lifecycleStateService: LifecycleStateService,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
    private val notificationSender: NotificationSender,
    private val extensionProperties: ExtensionProperties,
    private val clock: Clock,
) {
    /**
     * 앱 행 잠금 안에서 확인한 뒤 사용 기한을 지금부터 90일로 바꾸고, `EXTENDED`를 기록하고, 담당자에게 `[연장 완료]`를 보냅니다.
     * 자동 중지가 시작되기 전이면 응답 기한이 지나도 연장할 수 있고, 시작된 뒤에는 진행 중 작업으로 409입니다.
     *
     * @param projectId 앱 ID
     * @return 앱 ID와 새 사용 기한
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 담당자·관리자가 아닐 때 (403, ERR-COMMON-03),
     *   가동 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01), 담당자인데 비활성이 아닐 때 (409, ERR-SVC-02)
     */
    @Transactional
    fun extend(projectId: Long): ExtendResponse {
        val member = currentMemberService.requireActive()
        val lock = appOperationLock.lock(projectId)
        if (lock == AppLockResult.NotFound) throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        // 앱은 잠근 뒤에 읽습니다(AppOperationLock).
        val app = findAuthorized(projectId, member)
        if (lock !is AppLockResult.Acquired || lock.status !in EXTENDABLE) throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
        if (!member.isAdmin && !isInactive(projectId)) throw BusinessException(ErrorCode.NOT_EXTENDABLE)

        val expiresAt = OffsetDateTime.now(clock).plusDays(EXTEND_DAYS)
        val expiresOn = expiresAt.atZoneSameInstant(clock.zone).toLocalDate()
        appRuntimeRepository.updateExpiresAt(projectId, expiresAt)
        lifecycleEventRecorder.record(projectId, LifecycleEventType.EXTENDED, member.id, detail = "사용 기한 $expiresOn")
        val message =
            NotificationMessage.forApp(
                NotificationMessage.title("연장 완료", app.name),
                "사용 기간을 ${EXTEND_DAYS}일 연장했습니다.\n새 사용 기한: $expiresOn\n연장한 사람: ${member.name}",
                projectId,
            )
        // 연장 완료는 담당자만 받습니다(9.4.1). 담당자가 퇴사했어도 관리자에게 돌리지 않습니다.
        val recipients = NotificationRecipients(owners = listOf(app.owner), redirectInactiveOwnersToAdmins = false)
        // 담당자가 직접 연장했으면 메일 없이 플랫폼 알림만 남깁니다(S15P31A406-444).
        if (member.id == app.owner.id) notificationSender.record(message, recipients) else notificationSender.send(message, recipients)
        return ExtendResponse(projectId, expiresAt)
    }

    /**
     * 연장 화면이 버튼과 안내 문구를 고를 상태를 조회합니다. 연장할 수 없는 이유는 진행 중 작업, 상태, 비활성 여부 순으로 봅니다.
     *
     * @param projectId 앱 ID
     * @return 앱 정보와 연장 가능 여부
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 담당자·관리자가 아닐 때 (403, ERR-COMMON-03)
     */
    @Transactional(readOnly = true)
    fun extension(projectId: Long): ExtensionResponse {
        val member = currentMemberService.requireActive()
        val app = findAuthorized(projectId, member)
        val state = checkNotNull(lifecycleStateService.find(projectId, LocalDate.now(clock))) { "앱이 없습니다. appId=$projectId" }
        val blockedReason =
            when {
                state.currentOperation?.operation == Operation.STOP -> ExtensionBlockedReason.STOPPING
                state.currentOperation != null -> ExtensionBlockedReason.OTHER_OPERATION
                state.status !in EXTENDABLE -> ExtensionBlockedReason.STOPPED
                !member.isAdmin && !state.inactive -> ExtensionBlockedReason.NOT_INACTIVE
                else -> null
            }
        return ExtensionResponse(
            projectId = projectId,
            name = app.name,
            status = app.status,
            lastAccessedAt = app.lastAccessedAt,
            respondUntil = state.respondUntil,
            expiresAt = app.expiresAt,
            extendable = blockedReason == null,
            blockedReason = blockedReason,
            adminContact = extensionProperties.contact,
        )
    }

    /** 앱을 읽고, 요청한 회원이 그 앱의 담당자이거나 관리자인지 확인합니다. */
    private fun findAuthorized(
        projectId: Long,
        member: Member,
    ): App {
        val app = appRepository.findById(projectId).orElseThrow { BusinessException(ErrorCode.PROJECT_NOT_FOUND) }
        if (!member.isAdmin && app.owner.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        return app
    }

    private fun isInactive(projectId: Long): Boolean = lifecycleStateService.find(projectId, LocalDate.now(clock))?.inactive == true

    private val Member.isAdmin get() = role == MemberRole.ADMIN

    private companion object {
        /** 연장 기간(기능 명세서 9.3.4) */
        const val EXTEND_DAYS = 90L

        /** 연장을 받는 가동 상태(기능 명세서 0.1) */
        val EXTENDABLE = setOf(AppStatus.DEVELOPING, AppStatus.OPERATING)
    }
}
