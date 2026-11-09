package kr.co.gscode.management.service.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.dto.OwnerResponse
import kr.co.gscode.management.lifecycle.service.AppLockResult
import kr.co.gscode.management.lifecycle.service.AppOperationLock
import kr.co.gscode.management.lifecycle.service.LifecycleEventRecorder
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.service.client.DeploymentProjectClient
import kr.co.gscode.management.service.dto.ChangeOwnerResponse
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Connection
import javax.sql.DataSource

/**
 * 담당 현업자를 바꿉니다(OPS-12, 기능 명세서 9.1.8). 담당자 열은 배포 플랫폼이 관리하므로 PROJ-06으로 바꾸고, 운영 관리는 확인·기록·알림을 맡습니다.
 *
 * 배포 플랫폼도 앱 행을 잠그고 바꾸므로, 앱 행을 잠근 채 PROJ-06을 부르면 서로를 기다립니다. 그래서 잠금을 두 번 잡습니다.
 * 1. 앱 행 잠금 안에서 상태·진행 중 작업·새 담당자를 확인하고 잠금을 풉니다.
 * 2. 잠금 없이 PROJ-06을 부릅니다. 실패하면 502이고 기록·알림을 남기지 않습니다. 다만 시간 초과처럼 응답만 받지 못했고 배포 플랫폼이
 *    이미 담당자를 바꿨으면(공유 DB의 `app.owner_id`가 새 담당자) 성공으로 보고 3으로 넘어갑니다. 그러지 않으면 바뀐 담당자에 기록·알림이 빠지고,
 *    다시 요청해도 "지금 담당자와 같습니다"로 막힙니다.
 * 3. 다시 앱 행을 잠그고 `OWNER_CHANGED`를 기록한 뒤 이전·새 담당자에게 알립니다.
 *
 * 1과 2 사이에 다른 작업이 시작될 수 있는 짧은 틈은 남습니다. 담당자는 이미 배포 플랫폼에서 바뀌었으므로 3은 상태와 관계없이 기록합니다.
 *
 * 같은 앱의 담당 변경은 1~3 전체를 앱별 advisory lock으로 하나씩만 처리합니다. 두 요청이 같은 이전 담당자를 읽고 겹치면 나중 기록이
 * 중간 담당자를 건너뛰어(A → C) 그에게 알림이 빠지기 때문입니다. 앱 행이 아니라 별도 잠금이라 PROJ-06(배포 플랫폼이 앱 행을 잠금)과
 * 서로 기다리지 않고, 이미 다른 담당 변경이 진행 중이면 409입니다(S15P31A406-531).
 */
@Service
class ServiceOwnerService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val appOperationLock: AppOperationLock,
    private val lifecycleEventRecorder: LifecycleEventRecorder,
    private val notificationSender: NotificationSender,
    private val deploymentProjectClient: DeploymentProjectClient,
    private val transactionTemplate: TransactionTemplate,
    private val dataSource: DataSource,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 담당 현업자를 바꾼다.
     *
     * @param projectId 앱 ID
     * @param ownerId 새 담당자 회원 ID
     * @return 앱 ID와 새 담당자
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03), 앱이 없을 때 (404, ERR-PROJ-01),
     *   새 담당자가 없거나 퇴사자이거나 지금 담당자일 때 (400, ERR-COMMON-01, fields: ownerId),
     *   가동 상태가 아니거나 진행 중 작업이 있을 때 (409, ERR-SVC-01), PROJ-06이 실패했을 때 (502, ERR-COMMON-07)
     */
    fun changeOwner(
        projectId: Long,
        ownerId: Long,
    ): ChangeOwnerResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        return withOwnerChangeLock(projectId) { change(projectId, ownerId, admin) }
    }

    private fun change(
        projectId: Long,
        ownerId: Long,
        admin: Member,
    ): ChangeOwnerResponse {
        val change = checkNotNull(transactionTemplate.execute { check(projectId, ownerId) })
        try {
            deploymentProjectClient.changeOwner(projectId, ownerId)
        } catch (e: BusinessException) {
            if (transactionTemplate.execute { currentOwnerId(projectId) } != ownerId) throw e
            log.warn("배포 플랫폼 응답은 실패했지만 담당자가 이미 바뀌어 기록을 이어서 남깁니다. projectId={}, ownerId={}", projectId, ownerId)
        }
        val newOwner = checkNotNull(transactionTemplate.execute { record(projectId, admin, change) })
        return ChangeOwnerResponse(
            projectId,
            OwnerResponse(ownerId, newOwner.name, department = newOwner.department, retired = false, employeeNo = newOwner.employeeNo),
        )
    }

    private fun check(
        projectId: Long,
        ownerId: Long,
    ): OwnerChange {
        when (val lock = appOperationLock.lock(projectId)) {
            AppLockResult.NotFound -> throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
            is AppLockResult.Busy -> throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
            is AppLockResult.Acquired -> if (lock.status !in CHANGEABLE) throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
        }
        // 앱은 잠근 뒤에 읽습니다(AppOperationLock).
        val app = appRepository.findById(projectId).orElseThrow { BusinessException(ErrorCode.PROJECT_NOT_FOUND) }
        val previousOwnerId = checkNotNull(app.owner.id)
        val newOwner = memberRepository.findById(ownerId).orElse(null)
        val reason =
            when {
                newOwner == null -> "없는 회원입니다."
                newOwner.status != MemberStatus.ACTIVE -> "퇴사한 회원은 담당자로 정할 수 없습니다."
                ownerId == previousOwnerId -> "지금 담당자와 같습니다."
                else -> null
            }
        if (reason != null) throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("ownerId", reason)))
        return OwnerChange(app.name, previousOwnerId, ownerId)
    }

    private fun record(
        projectId: Long,
        admin: Member,
        change: OwnerChange,
    ): Member {
        // 다른 작업 기록과 순서가 섞이지 않게 다시 잠급니다.
        appOperationLock.lock(projectId)
        val previous = memberRepository.findById(change.previousOwnerId).orElseThrow()
        val newOwner = memberRepository.findById(change.newOwnerId).orElseThrow()
        lifecycleEventRecorder.record(
            projectId,
            LifecycleEventType.OWNER_CHANGED,
            admin.id,
            detail = "${label(previous)} → ${label(newOwner)}",
        )
        val message =
            NotificationMessage.forApp(
                NotificationMessage.title("담당 변경", change.appName),
                "담당자가 ${label(previous)}에서 ${label(newOwner)}(으)로 바뀌었습니다.",
                projectId,
            )
        // 담당 변경은 이전·새 담당자에게만 보냅니다. 이전 담당자가 퇴사했어도 관리자에게 돌리지 않습니다(9.4.1).
        // 메일은 새 담당자만 받고, 이전 담당자는 할 일이 없어 플랫폼 알림만 남깁니다(S15P31A406-444).
        notificationSender.send(message, NotificationRecipients(owners = listOf(newOwner), redirectInactiveOwnersToAdmins = false))
        notificationSender.record(message, NotificationRecipients(owners = listOf(previous), redirectInactiveOwnersToAdmins = false))
        return newOwner
    }

    /** 같은 앱의 담당 변경을 하나씩만 실행한다. 잠금은 DB 세션에 붙으므로 잡고 푸는 동안 같은 연결을 쓴다. 이미 잡혀 있으면 409. */
    private fun <T> withOwnerChangeLock(
        projectId: Long,
        action: () -> T,
    ): T =
        dataSource.connection.use { connection ->
            if (!connection.ownerChangeLock(projectId, acquire = true)) throw BusinessException(ErrorCode.INVALID_SERVICE_STATE)
            try {
                action()
            } finally {
                connection.ownerChangeLock(projectId, acquire = false)
            }
        }

    private fun Connection.ownerChangeLock(
        projectId: Long,
        acquire: Boolean,
    ): Boolean =
        prepareStatement("SELECT ${if (acquire) "pg_try_advisory_lock" else "pg_advisory_unlock"}(?, ?)").use {
            it.setInt(1, OWNER_CHANGE_LOCK_CLASS)
            it.setInt(2, Math.toIntExact(projectId))
            it.executeQuery().use { rs ->
                rs.next()
                rs.getBoolean(1)
            }
        }

    private fun currentOwnerId(projectId: Long): Long? =
        appRepository
            .findById(projectId)
            .orElse(null)
            ?.owner
            ?.id

    private fun label(member: Member) = "${member.name}(회원 ID: ${checkNotNull(member.id)})"

    /** 첫 잠금에서 확인한 값입니다. 엔티티 대신 ID를 넘겨, 두 번째 트랜잭션에서 다시 읽습니다. */
    private data class OwnerChange(
        val appName: String,
        val previousOwnerId: Long,
        val newOwnerId: Long,
    )

    private companion object {
        /** 담당 변경 잠금의 첫 키('ownr'). 배포 플랫폼의 앱 작업 잠금(1094995020)·리더 선출 키와 겹치지 않는다. */
        const val OWNER_CHANGE_LOCK_CLASS = 1870098034

        /** 담당 변경을 받는 가동 상태(기능 명세서 0.1) */
        val CHANGEABLE = setOf(AppStatus.DEVELOPING, AppStatus.OPERATING, AppStatus.STOPPED)
    }
}
