package kr.co.gscode.management.service.dto

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthState
import kr.co.gscode.management.lifecycle.domain.AppAction
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.OperationStatus
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.dto.CurrentOperationResponse
import kr.co.gscode.management.lifecycle.dto.OwnerResponse
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * OPS-09 운영 현황 요약입니다. 카드 숫자는 모두 앱 개수입니다(기능 명세서 9.1.1).
 *
 * @property total 폐기를 뺀 전체 = 가동 + 비활성 + 중지
 * @property checkedAt 요약을 계산한 시각
 */
data class ServiceSummaryResponse(
    val total: Int,
    val running: Running,
    val unhealthy: Unhealthy,
    val inactive: Int,
    val stopped: Stopped,
    val lifecycleHalted: LifecycleHalted,
    val checkedAt: OffsetDateTime,
) {
    /** 가동(비활성 제외)과 그중 심사 중인 앱 수 */
    data class Running(
        val count: Int,
        val reviewing: Int,
    )

    /** 가동·비활성 앱 중 앱 단위 헬스가 장애인 앱 수와 확인 불가인 앱 수 */
    data class Unhealthy(
        val count: Int,
        val unknown: Int,
    )

    /** 중지(`STOPPED`+`ARCHIVED`)와 각각의 수 */
    data class Stopped(
        val count: Int,
        val stopped: Int,
        val archived: Int,
    )

    /**
     * 자동 정리 중단 여부입니다. 최근 30일에 수집 공백일이 있으면 [halted]가 true입니다.
     * 공백일 조회(접속 기록 테이블)가 실패하면 둘 다 null이고 요약은 그대로 응답합니다.
     */
    data class LifecycleHalted(
        val halted: Boolean?,
        val gapDates: List<LocalDate>?,
    )
}

/**
 * OPS-01 앱 목록의 한 행입니다(한 행 = 앱 하나).
 *
 * @property inactive 비활성이면 감지일·알림일·응답 기한·남은 일수. 비활성이 아니면 null
 * @property environments 배포가 있는 환경. PROD, DEV 순서
 * @property usesAppDatabase 앱 데이터를 저장하는 앱인지. 앱 DB를 쓰는 앱도 `type`은 `FE_BE`라, 화면은 이 값으로 「프론트엔드 + 백엔드 + DB」를 표시합니다(S15P31A406-476)
 */
data class ServiceListItem(
    val projectId: Long,
    val name: String,
    val type: AppType,
    val status: AppStatus,
    val reviewing: Boolean,
    val inactive: InactiveResponse?,
    val currentOperation: CurrentOperationResponse?,
    val appHealth: HealthState,
    val environments: List<EnvironmentSummaryResponse>,
    val lastAccessedAt: OffsetDateTime?,
    val owner: OwnerResponse,
    val usesAppDatabase: Boolean,
)

/** 비활성 정보입니다. 알림 전이면 [notifiedOn]·[respondUntil]·[daysLeft]가 null입니다("알림 대기"). */
data class InactiveResponse(
    val detectedOn: LocalDate?,
    val notifiedOn: LocalDate?,
    val respondUntil: LocalDate?,
    val daysLeft: Int?,
)

/**
 * 목록 행의 환경 하나입니다.
 *
 * @property cpuPercent 5분 평균 CPU의 pod 하나 상한 대비 %. 정적 앱·`STOPPED` 이후·지표나 상한이 없거나 조회 실패면 null
 * @property memoryPercent 5분 평균 JVM 메모리의 pod 하나 상한 대비 %. null 조건은 [cpuPercent]와 같음
 */
data class EnvironmentSummaryResponse(
    val env: AppEnv,
    val health: HealthState,
    val cpuPercent: Int?,
    val memoryPercent: Int?,
)

/**
 * OPS-10 앱 상세입니다(기능 명세서 9.1.3). 정리 박스(`lifecycle`)·진행 중·직전 작업·`allowedActions`는 정리(B)의 파생 상태에서 채웁니다.
 *
 * @property domain 앱 도메인 이름. 환경별 전체 주소는 [environments]의 `url`입니다.
 */
data class ServiceDetailResponse(
    val projectId: Long,
    val name: String,
    val type: AppType,
    val status: AppStatus,
    val reviewing: Boolean,
    val owner: OwnerResponse,
    val domain: String,
    val repoUrl: String?,
    val template: TemplateResponse,
    val lastAccessedAt: OffsetDateTime?,
    val expiresAt: OffsetDateTime?,
    val createdAt: OffsetDateTime?,
    val environments: List<EnvironmentDetailResponse>,
    val lifecycle: LifecycleBoxResponse,
    val currentOperation: CurrentOperationResponse?,
    val lastOperation: LastOperationResponse?,
    val allowedActions: List<AppAction>,
)

data class TemplateResponse(
    val templateId: Long,
    val name: String,
)

/**
 * 상세의 환경 패널 하나입니다.
 *
 * @property artifact 배포 산출물(컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트)
 * @property url 환경별 전체 주소(DEV `{domain}.dev.{기본 도메인}`, PROD `{domain}.{기본 도메인}`)
 * @property lastDeployedAt 마지막 배포 시각(배포 플랫폼 내부 API). 배포 플랫폼이 모르거나 호출이 실패하면 null
 */
data class EnvironmentDetailResponse(
    val env: AppEnv,
    val artifact: String,
    val health: HealthState,
    val lastHealthyAt: OffsetDateTime?,
    val url: String,
    val lastDeployedAt: OffsetDateTime?,
)

/**
 * 상세의 정리 박스입니다.
 *
 * @property enteredOn 단계 진입일(비활성이면 감지일, 중지·보관·폐기면 그 기록의 날짜)
 * @property nextStageOn 응답 기한 / 보관 예정일 / 폐기 예정일 / 백업 삭제일. 가동 중이면 null
 * @property latestBackup 폐기 직전에 만든 백업(시각은 만든 때). 폐기 전이거나 백업 대상이 없으면 null
 */
data class LifecycleBoxResponse(
    val stage: Stage,
    val enteredOn: LocalDate?,
    val nextStageOn: LocalDate?,
    val daysLeft: Int?,
    val notifiedOn: LocalDate?,
    val respondUntil: LocalDate?,
    val backupTarget: BackupTarget,
    val latestBackup: BackupResponse?,
    val autoStopHalted: Boolean,
)

data class BackupResponse(
    val key: String,
    val createdAt: OffsetDateTime,
)

/** 가장 최근에 끝난 작업입니다. 실패했으면 [failedStep]에 단계, [detail]에 원인이 있습니다. */
data class LastOperationResponse(
    val operation: Operation,
    val status: OperationStatus,
    val failedStep: String?,
    val detail: String?,
    val finishedAt: OffsetDateTime,
)
