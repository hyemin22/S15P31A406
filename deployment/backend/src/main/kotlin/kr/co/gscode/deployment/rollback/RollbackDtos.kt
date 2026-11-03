package kr.co.gscode.deployment.rollback

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import java.time.OffsetDateTime

/**
 * 롤백 요청(DEP-13)입니다. 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 * [confirmDataLoss]는 포털 확인 창의 「데이터가 사라짐」 확인입니다. 앱 DB를 쓰는 앱은 true여야 하고(아니면 400), 다른 앱은 보지 않습니다.
 */
data class RollbackRequest(
    @field:Schema(description = "되돌릴 버전. 버전 목록(DEP-12)의 publishRequestId입니다.")
    @field:NotNull(message = "필수 값입니다.")
    val targetVersion: Long?,
    @field:Schema(
        description =
            "앱 DB를 쓰는 앱(DEP-12의 appDatabase가 true)은 그 버전의 백업 일시(backupCreatedAt) 뒤에 쌓인 데이터가 사라진다는 데 " +
                "사용자가 동의했으면 true로 보냅니다. 앱 DB를 쓰는 앱인데 true가 아니면 거절합니다.",
    )
    val confirmDataLoss: Boolean? = null,
)

/**
 * 버전 목록(DEP-12) 응답입니다. [versions]는 지금 공개 버전을 뺀 최근 승인 버전(최대 5개)이고, 최근 것부터입니다.
 * [blockedReason]이 있으면 지금은 어느 버전으로도 되돌릴 수 없습니다(운영 중이 아님, 공개 심사·확인용 배포·롤백 진행 중 등).
 * [appDatabase]는 공개 DB를 쓰는 앱이라 되돌리면 그 버전이 쓰던 DB 백업을 복원한다는 뜻입니다.
 */
data class RollbackVersionsResponse(
    val projectId: Long,
    val currentImageName: String?,
    val appDatabase: Boolean,
    val blockedReason: String?,
    val versions: List<RollbackVersionResponse>,
    val rollback: RollbackResponse?,
)

/**
 * 되돌릴 수 있는지 본 승인 버전 하나입니다. [available]이 false면 [unavailableReason]에 까닭을 적습니다.
 * 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업이 있어야 합니다. [backupCreatedAt]은 그 버전이 교체되며 백업한 일시로, 되돌리면 그 뒤 데이터가 사라집니다.
 * 백업은 [backupExpiresAt]에 지워집니다.
 */
data class RollbackVersionResponse(
    val publishRequestId: Long,
    val imageName: String,
    val changeLog: String,
    val approvedAt: OffsetDateTime,
    val available: Boolean,
    val unavailableReason: String?,
    val backupCreatedAt: OffsetDateTime?,
    val backupExpiresAt: OffsetDateTime?,
)

/** 롤백 한 건(DEP-13 응답, DEP-12의 가장 최근 롤백)입니다. [error]는 실패 사유입니다. */
data class RollbackResponse(
    val rollbackId: Long,
    val publishRequestId: Long,
    val imageName: String,
    val fromImageName: String,
    val restoresDatabase: Boolean,
    val status: RollbackStatus,
    val step: RollbackStep,
    val error: String?,
    val requestedAt: OffsetDateTime,
    val finishedAt: OffsetDateTime?,
) {
    companion object {
        fun of(rollback: AppRollback) =
            RollbackResponse(
                rollbackId = rollback.id,
                publishRequestId = rollback.publishRequestId,
                imageName = rollback.imageName,
                fromImageName = rollback.fromImageName,
                restoresDatabase = rollback.restoresDatabase,
                status = rollback.status,
                step = rollback.step,
                error = rollback.error,
                requestedAt = rollback.createdAt,
                finishedAt = rollback.finishedAt,
            )
    }
}
