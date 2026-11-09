package kr.co.gscode.management.lifecycle.domain

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.management.app.domain.AppStatus
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * 앱 하나의 파생 상태(기능 명세서 0.2, 0.3). DB 함수 `ops_app_lifecycle`이 계산한 값을 그대로 담습니다.
 * 날짜는 모두 KST 날짜입니다.
 *
 * @property reviewing 심사 중. 가장 최근 공개 요청이 승인 대기이거나 보완 요청 후 30일 이내
 * @property inactive 미접속(중단 예고 대상). 가동 상태이고 심사 중이 아니며 감지일 7일 전(미접속 23일째)이 지남
 * @property detectedOn 감지일 `D`(미접속 30일째, 사용 기한이 더 늦으면 그날). 미접속일 때만 값이 있음
 * @property notifiedOn 유효한 중단 예고일 `N`. 미접속이고 예고 뒤 접속·연장·재시작(지난 복구 포함)이 없을 때만 값이 있음
 * @property respondUntil 응답 기한(중단 예정일, `max(N + 7, D)`). [notifiedOn]과 함께 채워짐
 * @property adminNotified [notifiedOn] 이후 관리자 알림을 보냈는지. 이전 정책의 기록으로, 지금은 예고를 담당자·관리자에게 함께 보낸다
 * @property autoStopTarget 자동 중단 대상(유효한 예고, 응답 기한과 감지일이 지남)
 * @property autoStopHalted 같은 알림에 대한 자동 중지가 3번 실패해 자동 재시도를 멈췄는지(9.3.7)
 * @property enteredOn 지금 단계에 들어온 날. 미접속이면 감지일 - 7, 중단·비활성(지난 보관 포함)이면 그 기록의 날짜
 * @property nextStageOn 다음 단계 예정일. 미접속이면 중단 예정일(예고 전이면 없음), 중단(지난 보관 포함)이면 삭제 예정일
 * (중단일 + 90, 예고가 늦으면 예고일 + 7. 예고 전이면 오늘 예고할 때의 날짜), 이전 비활성이면 백업 삭제일(+90)
 * @property backupTarget 중단 때 백업 대상(9.3.5). 앱 타입과 데이터 소스로 정해짐
 * @property disposeNoticeDue 삭제 예고 대상(9.3.8). 삭제 7일 전부터이고 그 뒤로 예고하지 않았음
 * @property restorable 정리 배치가 비활성화했고 그 뒤 복구·최종 정리가 없음(DB 함수 `ops_app_restorable`). 백업 삭제일이 지났어도 최종 정리 전이면 true
 */
data class LifecycleState(
    val appId: Long,
    val status: AppStatus,
    val reviewing: Boolean,
    val inactive: Boolean,
    val detectedOn: LocalDate?,
    val notifiedOn: LocalDate?,
    val respondUntil: LocalDate?,
    val adminNotified: Boolean,
    val autoStopTarget: Boolean,
    val autoStopHalted: Boolean,
    val enteredOn: LocalDate?,
    val nextStageOn: LocalDate?,
    val currentOperation: CurrentOperation?,
    val lastOperation: LastOperation?,
    val latestBackup: Backup?,
    val backupTarget: BackupTarget,
    val disposeNoticeDue: Boolean,
    val restorable: Boolean,
) {
    /** 정리 단계(API 명세서 `Stage`). */
    val stage: Stage
        get() =
            when (status) {
                AppStatus.DEVELOPING, AppStatus.OPERATING -> if (inactive) Stage.INACTIVE else Stage.ACTIVE
                // 이전 보관 앱은 중단과 같이 다룬다(삭제 기준·예고·조기 삭제 동일).
                AppStatus.STOPPED, AppStatus.ARCHIVED -> Stage.STOPPED
                AppStatus.DISPOSED -> Stage.DISPOSED
            }

    /**
     * 다음 단계까지 남은 일수를 구한다.
     *
     * @param today KST 기준 오늘
     * @return 남은 일수. 다음 단계 예정일이 없으면 null, 지났으면 음수
     */
    fun daysLeft(today: LocalDate): Int? = nextStageOn?.let { ChronoUnit.DAYS.between(today, it).toInt() }

    /**
     * 최종 정리(9.3.14) 대상인지. 복구할 수 있는 비활성 앱이고, 백업 삭제일이 오늘이거나 지났고, 진행 중인 작업(복구)이 없다.
     *
     * @param today KST 기준 오늘
     */
    fun purgeDue(today: LocalDate): Boolean = restorable && currentOperation == null && nextStageOn?.isAfter(today) == false

    /**
     * 백업으로 복구(9.3.12)할 수 있는지. 복구할 수 있는 비활성 앱이고 백업 삭제일 전이다.
     * 백업 삭제일에는 최종 정리가 자원을 지우므로 그날부터는 시작하지 않는다.
     *
     * @param today KST 기준 오늘
     */
    fun canRestore(today: LocalDate): Boolean = restorable && nextStageOn?.isAfter(today) == true

    /**
     * 요청한 사람이 지금 할 수 있는 동작을 구한다(API 명세서 `allowedActions`). 화면은 이 값으로 버튼을 그린다.
     * 관리자만 동작할 수 있고, 진행 중인 작업이 있으면 아무 동작도 할 수 없다.
     *
     * @param roles 요청한 사람의 역할
     * @param today KST 기준 오늘(복구 기한)
     * @return 상태(기능 명세서 0.1)별로 허용된 동작
     */
    fun allowedActions(
        roles: Set<PlatformRole>,
        today: LocalDate,
    ): List<AppAction> {
        if (PlatformRole.ADMIN !in roles || currentOperation != null) return emptyList()
        return when (status) {
            AppStatus.DEVELOPING, AppStatus.OPERATING -> listOf(AppAction.STOP, AppAction.EXTEND, AppAction.CHANGE_OWNER)
            AppStatus.STOPPED ->
                if (nextStageOn?.isAfter(today) !=
                    false
                ) {
                    listOf(AppAction.RESTART, AppAction.DELETE, AppAction.CHANGE_OWNER)
                } else {
                    listOf(AppAction.DELETE, AppAction.CHANGE_OWNER)
                }
            // 2단계(ADR 0033) 전에 보관된 앱은 실행 자원이 없어 재시작할 수 없다. 중단 앱처럼 영구 삭제만 할 수 있다(LC-03).
            AppStatus.ARCHIVED -> listOf(AppAction.DELETE)
            AppStatus.DISPOSED -> if (canRestore(today)) listOf(AppAction.RESTORE) else emptyList()
        }
    }

    /** 진행 중인 작업. [actorId]가 null이면 시스템(배치)이 시작한 작업입니다. */
    data class CurrentOperation(
        val operation: Operation,
        val startedAt: OffsetDateTime,
        val actorId: Long?,
    )

    /** 가장 최근에 끝난 작업. 실패했으면 [failedStep]에 단계(API 명세서 `failedStep` 값), [detail]에 원인이 있습니다. */
    data class LastOperation(
        val operation: Operation,
        val status: OperationStatus,
        val failedStep: String?,
        val detail: String?,
        val finishedAt: OffsetDateTime,
    )

    /** 가장 최근 백업(폐기 직전, 2단계 전에는 중지 때 만든 백업). */
    data class Backup(
        val key: String,
        val createdAt: OffsetDateTime,
    )
}

/** 정리 단계(API 명세서 `Stage`). `ACTIVE`·`INACTIVE`는 가동 상태에서 계산합니다. */
enum class Stage {
    ACTIVE,
    INACTIVE,
    STOPPED,
    ARCHIVED,
    DISPOSED,
}

/** 폐기 전 백업 대상(API 명세서 `BackupTarget`, 기능 명세서 9.3.5). DB 함수 `ops_app_lifecycle`이 정한다. */
enum class BackupTarget {
    /** 앱 데이터가 없음(`STATIC_WEBSITE`, `FE_ONLY`, 테이블명이 있는 앱 전용 테이블이 없는 `FE_BE`·`FE_BE_DB`). 백업 단계를 건너뜀 */
    NONE,

    /** 공용 DB의 앱 전용 테이블(`SHARED_RDBMS` 데이터 소스의 `PRIVATE_APP_TABLE` 권한이고 테이블명이 있음) */
    SHARED_DB_TABLES,

    /** pod 안의 앱 DB. 앱 차트에 데이터 볼륨이 없어 지금은 판정되지 않음(미결 13). 볼륨이 생기면 다시 씀 */
    POD_DB,

    /**
     * 앱 전용 DB의 공개 DB(ADR 0035, DB 변경 0010). 운영 관리의 앱 DB 백업·삭제는 S15P31A406-350에서 만든다.
     * 그 전에는 실제 백업 모드의 사전 점검이 실패해 데이터를 지우지 않고 중단 상태로 둔다.
     */
    APP_DB,
}

/**
 * 정리 단계별 앱 수(운영 현황 요약 OPS-09 카드). 장애 수는 헬스 상태(`app_health`)에서 따로 셉니다.
 *
 * @property total 폐기를 뺀 전체
 * @property running 가동(`DEVELOPING`·`OPERATING`) 중 비활성이 아닌 앱
 * @property runningReviewing [running] 중 심사 중인 앱
 * @property inactive 비활성
 * @property stopped 중지(`STOPPED`)
 * @property archived 정리 2단계 전에 보관된 앱(`ARCHIVED`)
 */
data class StageCounts(
    val total: Int,
    val running: Int,
    val runningReviewing: Int,
    val inactive: Int,
    val stopped: Int,
    val archived: Int,
)

/** 앱에 할 수 있는 동작(API 명세서 `Action`). */
enum class AppAction {
    DELETE,
    STOP,
    RESTART,

    /** 비활성 앱을 백업으로 복구(LC-04) */
    RESTORE,
    EXTEND,
    CHANGE_OWNER,
}
