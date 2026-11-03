package kr.co.gscode.deployment.rollback

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

/** 롤백의 상태입니다(플랫폼 DB `app_rollback_status`). */
enum class RollbackStatus { IN_PROGRESS, SUCCEEDED, FAILED }

/**
 * 롤백 단계입니다(플랫폼 DB `app_rollback_step`). 앱 DB를 쓰는 앱만 `RESERVE_SPACE`·`LOCK_WRITES`·`RESTORE`·`UNLOCK_WRITES`를 거칩니다.
 * 컨테이너 앱은 `DEPLOY`부터, 정적 앱은 `DEPLOY`에서 바로 `SWITCH_ROUTE`로 갑니다.
 */
enum class RollbackStep {
    RESERVE_SPACE,
    LOCK_WRITES,
    RESTORE,
    DEPLOY,
    SWITCH_ROUTE,
    UNLOCK_WRITES,
    ;

    /** 공개 주소를 바꾸기 전입니다. 이때 멈추거나 실패하면 지금 공개 버전을 그대로 두고 실패로 끝냅니다. */
    val isBeforeSwitch: Boolean
        get() = ordinal < SWITCH_ROUTE.ordinal
}

/** `app_rollback` 행 하나입니다. */
data class AppRollback(
    val id: Long,
    val appId: Long,
    val requesterId: Long,
    val publishRequestId: Long,
    val imageName: String,
    val fromImageName: String,
    val deploymentId: String,
    val backupKey: String?,
    val status: RollbackStatus,
    val step: RollbackStep,
    val stepAt: OffsetDateTime,
    val error: String?,
    val createdAt: OffsetDateTime,
    val finishedAt: OffsetDateTime?,
) {
    /** 앱 DB 백업을 복원하는 롤백입니다. */
    val restoresDatabase: Boolean
        get() = backupKey != null
}

/** 공개된 적 있는 버전 하나입니다. 그 버전을 공개한 승인 요청입니다. */
data class ApprovedVersion(
    val publishRequestId: Long,
    val imageName: String,
    val changeLog: String,
    val approvedAt: OffsetDateTime,
)

/** 그 버전이 쓰던 공개 DB의 백업입니다. [createdAt]은 그 DB를 지운(백업한) 일시, 곧 그 버전이 교체된 일시입니다. */
data class VersionBackup(
    val appDatabaseId: Long,
    val backupKey: String,
    val createdAt: OffsetDateTime,
)

/** 플랫폼 DB의 `app_rollback`을 읽고 씁니다. 상태·단계는 진행 중(`IN_PROGRESS`)일 때만 바꾸고, 바꿨는지를 돌려줍니다. */
@Repository
class AppRollbackRepository(
    private val jdbc: JdbcTemplate,
) {
    fun insert(
        appId: Long,
        requesterId: Long,
        publishRequestId: Long,
        imageName: String,
        fromImageName: String,
        deploymentId: String,
        backupKey: String?,
        step: RollbackStep,
    ): AppRollback =
        jdbc
            .query(
                """
                INSERT INTO app_rollback (app_id, requester_id, publish_request_id, image_name, from_image_name, deployment_id, backup_key, step)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::app_rollback_step) RETURNING *
                """.trimIndent(),
                MAPPER,
                appId,
                requesterId,
                publishRequestId,
                imageName,
                fromImageName,
                deploymentId,
                backupKey,
                step.name,
            ).single()

    fun find(id: Long): AppRollback? = jdbc.query("SELECT * FROM app_rollback WHERE app_rollback_id = ?", MAPPER, id).singleOrNull()

    /** 행을 잠그고 읽습니다. 주소 전환처럼 앱 행을 잠근 트랜잭션 안에서 부릅니다. */
    fun findForUpdate(id: Long): AppRollback? =
        jdbc.query("SELECT * FROM app_rollback WHERE app_rollback_id = ? FOR UPDATE", MAPPER, id).singleOrNull()

    /** 앱의 가장 최근 롤백입니다. */
    fun findLatest(appId: Long): AppRollback? =
        jdbc
            .query("SELECT * FROM app_rollback WHERE app_id = ? ORDER BY app_rollback_id DESC LIMIT 1", MAPPER, appId)
            .singleOrNull()

    fun existsInProgress(appId: Long): Boolean =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM app_rollback WHERE app_id = ? AND status = 'IN_PROGRESS')",
            Boolean::class.java,
            appId,
        ) == true

    fun findIdsInProgress(): List<Long> =
        jdbc
            .queryForList(
                "SELECT app_rollback_id FROM app_rollback WHERE status = 'IN_PROGRESS' ORDER BY app_rollback_id",
                Long::class.java,
            ).filterNotNull()

    fun move(
        id: Long,
        step: RollbackStep,
    ): Boolean =
        jdbc.update(
            "UPDATE app_rollback SET step = ?::app_rollback_step, step_at = CURRENT_TIMESTAMP WHERE app_rollback_id = ? AND status = 'IN_PROGRESS'",
            step.name,
            id,
        ) == 1

    fun succeed(id: Long): Boolean =
        jdbc.update(
            "UPDATE app_rollback SET status = 'SUCCEEDED', finished_at = CURRENT_TIMESTAMP WHERE app_rollback_id = ? AND status = 'IN_PROGRESS'",
            id,
        ) == 1

    fun fail(
        id: Long,
        error: String,
    ): Boolean =
        jdbc.update(
            """
            UPDATE app_rollback SET status = 'FAILED', error = ?, finished_at = CURRENT_TIMESTAMP
            WHERE app_rollback_id = ? AND status = 'IN_PROGRESS'
            """.trimIndent(),
            error,
            id,
        ) == 1

    /** 앱의 승인된(APPROVED) 공개 요청을 승인한 차례의 반대로 읽습니다. 같은 버전을 다시 승인한 요청도 들어 있습니다. */
    fun approvedVersions(appId: Long): List<ApprovedVersion> =
        jdbc.query(
            """
            SELECT publish_request_id, image_name, change_log, closed_at FROM publish_request
            WHERE app_id = ? AND status = 'APPROVED' AND closed_at IS NOT NULL
            ORDER BY closed_at DESC, publish_request_id DESC
            """.trimIndent(),
            { rs, _ ->
                ApprovedVersion(
                    rs.getLong("publish_request_id"),
                    rs.getString("image_name"),
                    rs.getString("change_log"),
                    rs.getObject("closed_at", OffsetDateTime::class.java),
                )
            },
            appId,
        )

    /**
     * 그 버전([imageName])이 쓰던 공개 DB 중 [since] 뒤에 S3에 백업하고 지운 가장 최근 것입니다. 없으면 null입니다.
     * 공개 승인 전환이 만든 공개 DB는 그 공개 요청의 산출물로, 롤백이 복원한 공개 DB는 그 롤백의 산출물로 버전을 정합니다.
     */
    fun latestBackup(
        appId: Long,
        imageName: String,
        since: OffsetDateTime,
    ): VersionBackup? =
        jdbc
            .query(
                """
                SELECT d.app_database_id, d.backup_key, d.dropped_at FROM app_database d
                LEFT JOIN publish_request p ON p.publish_request_id = d.publish_request_id
                LEFT JOIN app_rollback r ON r.deployment_id = d.deployment_id AND r.app_id = d.app_id
                WHERE d.app_id = ? AND d.env = 'PROD' AND d.status = 'DROPPED' AND d.backup_key IS NOT NULL AND d.dropped_at > ?
                  AND COALESCE(p.image_name, r.image_name) = ?
                ORDER BY d.dropped_at DESC, d.app_database_id DESC LIMIT 1
                """.trimIndent(),
                { rs, _ ->
                    VersionBackup(
                        rs.getLong("app_database_id"),
                        rs.getString("backup_key"),
                        rs.getObject("dropped_at", OffsetDateTime::class.java),
                    )
                },
                appId,
                since,
                imageName,
            ).singleOrNull()

    private companion object {
        val MAPPER =
            RowMapper { rs, _ ->
                AppRollback(
                    id = rs.getLong("app_rollback_id"),
                    appId = rs.getLong("app_id"),
                    requesterId = rs.getLong("requester_id"),
                    publishRequestId = rs.getLong("publish_request_id"),
                    imageName = rs.getString("image_name"),
                    fromImageName = rs.getString("from_image_name"),
                    deploymentId = rs.getString("deployment_id"),
                    backupKey = rs.getString("backup_key"),
                    status = RollbackStatus.valueOf(rs.getString("status")),
                    step = RollbackStep.valueOf(rs.getString("step")),
                    stepAt = rs.getObject("step_at", OffsetDateTime::class.java),
                    error = rs.getString("error"),
                    createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
                    finishedAt = rs.getObject("finished_at", OffsetDateTime::class.java),
                )
            }
    }
}
