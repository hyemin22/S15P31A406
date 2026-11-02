package kr.co.gscode.management.lifecycle.dto

import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.domain.AppSummary
import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.OperationStatus
import java.time.LocalDate
import java.time.OffsetDateTime

/** 정리 현황(LC-01)의 앱 한 건입니다. */
data class LifecycleListItem(
    val projectId: Long,
    val name: String,
    val type: AppType,
    val environments: List<AppEnv>,
    val owner: OwnerResponse,
    /** 단계 진입일: 감지일 `D` / 중지일 `S` / 폐기일 `P`(지난 보관 앱은 보관일) */
    val enteredOn: LocalDate?,
    val notifiedOn: LocalDate?,
    /** 응답 기한 / `S+30`(폐기 예정일) / `P+90`(백업 삭제일). 비활성인데 알림 전이면 null("알림 대기") */
    val nextStageOn: LocalDate?,
    val daysLeft: Int?,
    val currentOperation: CurrentOperationResponse?,
    val lastOperationFailed: Boolean,
    val autoStopHalted: Boolean,
) {
    companion object {
        fun of(
            app: AppSummary,
            state: LifecycleState,
            currentOperationActor: ActorResponse?,
            today: LocalDate,
        ) = LifecycleListItem(
            projectId = state.appId,
            name = app.name,
            type = app.runtime.type,
            environments = app.runtime.environments.sorted(),
            owner = OwnerResponse.from(app.owner),
            enteredOn = state.enteredOn,
            notifiedOn = state.notifiedOn,
            nextStageOn = state.nextStageOn,
            daysLeft = state.daysLeft(today),
            currentOperation = state.currentOperation?.let { CurrentOperationResponse(it.operation, it.startedAt, currentOperationActor) },
            lastOperationFailed = state.lastOperation?.status == OperationStatus.FAILED,
            autoStopHalted = state.autoStopHalted,
        )
    }
}

/**
 * 담당 현업자입니다.
 *
 * @property department 검증된 표시 이름에서 읽은 부서. 이전 회원은 재로그인 전까지 null일 수 있습니다.
 */
data class OwnerResponse(
    val memberId: Long,
    val name: String,
    val department: String?,
    val retired: Boolean,
    val employeeNo: String? = null,
) {
    companion object {
        fun from(owner: AppSummary.Owner) = OwnerResponse(owner.memberId, owner.name, owner.department, owner.retired, owner.employeeNo)
    }
}

/** 진행 중인 작업입니다. 비동기 작업 뒤 이 값이 null이 될 때까지 다시 조회합니다. */
data class CurrentOperationResponse(
    val operation: Operation,
    val startedAt: OffsetDateTime,
    val actor: ActorResponse?,
) {
    val status = OperationStatus.IN_PROGRESS
}

/** 작업·기록의 수행자입니다. 시스템이 남긴 기록이면 null입니다. */
data class ActorResponse(
    val memberId: Long,
    val name: String,
)

/** 처리 이력(OPS-11)의 기록 한 건입니다. */
data class LifecycleEventItem(
    val eventId: Long,
    val type: LifecycleEventType,
    val actor: ActorResponse?,
    val detail: String?,
    /** 실패 단계(`*_FAILED`만) */
    val failedStep: String?,
    /** 백업 S3 키(`DISPOSED`와 백업 뒤 실패한 `DISPOSE_FAILED`, 지난 기록은 `STOPPED`) */
    val backupKey: String?,
    /** 응답 기한(`OWNER_NOTIFIED`만) */
    val respondUntil: LocalDate?,
    val createdAt: OffsetDateTime,
) {
    companion object {
        fun from(event: LifecycleEvent) =
            LifecycleEventItem(
                eventId = checkNotNull(event.id),
                type = event.type,
                actor = event.actor?.let { ActorResponse(checkNotNull(it.id), it.name) },
                detail = event.detail,
                failedStep = event.failedStep,
                backupKey = event.backupKey,
                respondUntil = event.respondUntil,
                createdAt = checkNotNull(event.createdAt),
            )
    }
}

/** 비동기 작업을 시작했다는 202 응답 본문입니다(OPS-06·07, LC-03·04 공통). */
data class OperationStartedResponse(
    val projectId: Long,
    val operation: Operation,
    val eventId: Long,
    val startedAt: OffsetDateTime,
) {
    val status = OperationStatus.IN_PROGRESS
}

/**
 * 재시작 전 점검 조회(OPS-20, S15P31A406-399)입니다. [ready]가 false면 서비스 상세의 「서비스 복구」 버튼을 막고 [blockers]를 보여 줍니다.
 * 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시켜야 [ready]가 됩니다.
 */
data class RestartCheckResponse(
    val ready: Boolean,
    val blockers: List<RestartBlockerItem>,
)

/** 재시작하면 띄울 수 없는 환경 하나의 이유([reason])와 할 일([action])입니다. */
data class RestartBlockerItem(
    val env: AppEnv,
    val reason: String,
    val action: String,
)

/** 실패한 release 정리(OPS-21, S15P31A406-399) 결과입니다. 확인용 주소가 [revertedFrom]에서 [revertedTo](마지막 정상 release)로 바뀌었습니다. */
data class DevReleaseRevertResponse(
    val projectId: Long,
    val revertedFrom: String,
    val revertedTo: String,
)
