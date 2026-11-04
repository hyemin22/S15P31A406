package kr.co.gscode.deployment.appdb

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import java.time.OffsetDateTime

/** 앱 DB의 상태입니다(플랫폼 DB `app_database_status`). */
enum class AppDatabaseStatus {
    /** 예약됨. 만들기·복제·마이그레이션 중입니다. 이 행이 용량 예약입니다. */
    CREATING,

    /** 그 환경의 pod가 씁니다. 앱·환경마다 하나입니다. */
    ACTIVE,

    /** 교체됐거나 전환이 실패해 백업·삭제를 기다립니다. */
    RETIRED,

    /** 지웠습니다. 예약을 돌려줍니다. */
    DROPPED,
}

/** `app_database` 행 하나입니다. [name]은 `app_{앱 ID}_{앱 DB ID}`(생성 열)입니다. */
data class AppDatabase(
    val id: Long,
    val appId: Long,
    val env: AppDbEnv,
    val name: String,
    val status: AppDatabaseStatus,
    val deploymentId: String?,
    val publishRequestId: Long?,
    val sizeBytes: Long?,
    val sizeMeasuredAt: OffsetDateTime?,
    val migrationDurationMs: Int?,
    val backupKey: String?,
    val createdAt: OffsetDateTime,
    val droppedAt: OffsetDateTime?,
)

/** 플랫폼 DB의 `app_database`(DB 변경 0010)를 읽고 씁니다. 상태 전이는 기대한 상태일 때만 바꾸고, 아니면 [IllegalStateException]입니다. */
class AppDatabaseRepository(
    private val jdbc: JdbcTemplate,
) {
    /** 예약 행을 넣습니다. 용량 예약 트랜잭션([AppDbCapacity.reserve]) 안에서 부릅니다. */
    fun insertCreating(
        appId: Long,
        env: AppDbEnv,
        deploymentId: String?,
        publishRequestId: Long?,
    ): AppDatabase =
        jdbc
            .query(
                """
                INSERT INTO app_database (app_id, env, deployment_id, publish_request_id)
                VALUES (?, ?::app_env, ?, ?) RETURNING *
                """.trimIndent(),
                MAPPER,
                appId,
                env.name,
                deploymentId,
                publishRequestId,
            ).single()

    fun find(id: Long): AppDatabase? = jdbc.query("SELECT * FROM app_database WHERE app_database_id = ?", MAPPER, id).singleOrNull()

    fun get(id: Long): AppDatabase = find(id) ?: throw IllegalArgumentException("앱 DB가 없습니다: $id")

    /** 보존된 배포 정의에 적힌 DB를 찾는다. 다른 앱의 DB는 반환하지 않는다. */
    fun findByName(
        appId: Long,
        name: String,
    ): AppDatabase? = jdbc.query("SELECT * FROM app_database WHERE app_id = ? AND name = ?", MAPPER, appId, name).singleOrNull()

    /** 중단 복구 때 원래 이름으로 용량을 다시 예약한다. 예약 잠금 안에서만 부른다. */
    fun reserveDropped(id: Long): AppDatabase {
        val updated =
            jdbc.update(
                "UPDATE app_database SET status = 'CREATING', dropped_at = NULL WHERE app_database_id = ? AND status = 'DROPPED'",
                id,
            )
        check(updated == 1) { "삭제한 앱 DB만 다시 예약할 수 있습니다" }
        return get(id)
    }

    fun findActive(
        appId: Long,
        env: AppDbEnv,
    ): AppDatabase? =
        jdbc
            .query(
                "SELECT * FROM app_database WHERE app_id = ? AND env = ?::app_env AND status = 'ACTIVE'",
                MAPPER,
                appId,
                env.name,
            ).singleOrNull()

    fun requestUnlock(appId: Long) {
        jdbc.update(
            "INSERT INTO app_db_recovery(app_id,unlock_needed) VALUES (?,true) ON CONFLICT(app_id) DO UPDATE SET unlock_needed = true",
            appId,
        )
    }

    fun completeUnlock(appId: Long) {
        jdbc.update("DELETE FROM app_db_recovery WHERE app_id = ?", appId)
    }

    fun recoveryAppIds(): List<Long> =
        jdbc
            .queryForList(
                "SELECT app_id FROM app_db_recovery UNION SELECT app_id FROM app_database WHERE status = 'RETIRED'",
                Long::class.java,
            ).filterNotNull()

    /** 지우지 않은 앱 DB입니다(공개·테스트·만드는 중·백업 대기). */
    fun findLive(appId: Long): List<AppDatabase> =
        jdbc.query("SELECT * FROM app_database WHERE app_id = ? AND status <> 'DROPPED' ORDER BY app_database_id", MAPPER, appId)

    /** 그 release([deploymentId])가 쓰는 [env] 환경의 앱 DB 중 가장 최근 것입니다. 확인용 배포의 테스트 DB를 찾을 때 씁니다. */
    fun findByDeployment(
        deploymentId: String,
        env: AppDbEnv,
    ): AppDatabase? =
        jdbc
            .query(
                "SELECT * FROM app_database WHERE deployment_id = ? AND env = ?::app_env ORDER BY app_database_id DESC LIMIT 1",
                MAPPER,
                deploymentId,
                env.name,
            ).singleOrNull()

    /** 그 공개 요청의 공개 승인 전환이 만든 공개 DB 중 가장 최근 것입니다. 전환 실패 처리와 중단 복구가 찾습니다. */
    fun findByPublishRequest(publishRequestId: Long): AppDatabase? =
        jdbc
            .query(
                "SELECT * FROM app_database WHERE publish_request_id = ? ORDER BY app_database_id DESC LIMIT 1",
                MAPPER,
                publishRequestId,
            ).singleOrNull()

    /** 용량 예약 수(지우지 않은 행 전부)입니다. */
    fun countReserved(): Long = jdbc.queryForObject("SELECT count(*) FROM app_database WHERE status <> 'DROPPED'", Long::class.java) ?: 0

    /** 이전 `ACTIVE`를 `RETIRED`로, [id]를 `CREATING`에서 `ACTIVE`로 바꿉니다. 같은 트랜잭션에서 부릅니다. 이전 행을 돌려줍니다. */
    fun activate(id: Long): AppDatabase? {
        val target = get(id)
        val previous = findActive(target.appId, target.env)
        previous?.let { transition(it.id, AppDatabaseStatus.ACTIVE, AppDatabaseStatus.RETIRED) }
        transition(id, AppDatabaseStatus.CREATING, AppDatabaseStatus.ACTIVE)
        return previous
    }

    fun retire(id: Long) = transition(id, AppDatabaseStatus.ACTIVE, AppDatabaseStatus.RETIRED)

    /** 지운 것으로 기록합니다. [from]이 아니면 실패합니다. */
    fun markDropped(
        id: Long,
        from: Set<AppDatabaseStatus>,
        backupKey: String?,
    ) {
        val updated =
            jdbc.update(
                """
                UPDATE app_database SET status = 'DROPPED', dropped_at = CURRENT_TIMESTAMP, backup_key = COALESCE(?, backup_key)
                WHERE app_database_id = ? AND status::text = ANY (?)
                """.trimIndent(),
                backupKey,
                id,
                from.map { it.name }.toTypedArray(),
            )
        check(updated == 1) { "앱 DB $id 를 지운 것으로 바꿀 수 없습니다(지금 상태가 $from 이 아님)." }
    }

    fun setBackupKey(
        id: Long,
        backupKey: String,
    ) {
        jdbc.update("UPDATE app_database SET backup_key = ? WHERE app_database_id = ?", backupKey, id)
    }

    fun setMigrationDuration(
        id: Long,
        durationMs: Int,
    ) {
        jdbc.update("UPDATE app_database SET migration_duration_ms = ? WHERE app_database_id = ?", durationMs, id)
    }

    /** 1분 측정 결과를 DB 이름으로 맞춰 남깁니다. 지운 행은 건드리지 않습니다. */
    fun updateSizes(sizes: Map<String, Long>) {
        if (sizes.isEmpty()) return
        jdbc.batchUpdate(
            "UPDATE app_database SET size_bytes = ?, size_measured_at = CURRENT_TIMESTAMP WHERE name = ? AND status <> 'DROPPED'",
            sizes.map { (name, size) -> arrayOf<Any>(size, name) },
        )
    }

    private fun transition(
        id: Long,
        from: AppDatabaseStatus,
        to: AppDatabaseStatus,
    ) {
        val updated =
            jdbc.update(
                "UPDATE app_database SET status = ?::app_database_status WHERE app_database_id = ? AND status = ?::app_database_status",
                to.name,
                id,
                from.name,
            )
        check(updated == 1) { "앱 DB $id 를 $from 에서 $to 로 바꿀 수 없습니다." }
    }

    private companion object {
        val MAPPER =
            RowMapper { rs, _ ->
                AppDatabase(
                    id = rs.getLong("app_database_id"),
                    appId = rs.getLong("app_id"),
                    env = AppDbEnv.valueOf(rs.getString("env")),
                    name = rs.getString("name"),
                    status = AppDatabaseStatus.valueOf(rs.getString("status")),
                    deploymentId = rs.getString("deployment_id"),
                    publishRequestId = rs.getObject("publish_request_id", java.lang.Long::class.java)?.toLong(),
                    sizeBytes = rs.getObject("size_bytes", java.lang.Long::class.java)?.toLong(),
                    sizeMeasuredAt = rs.getObject("size_measured_at", OffsetDateTime::class.java),
                    migrationDurationMs = rs.getObject("migration_duration_ms", Integer::class.java)?.toInt(),
                    backupKey = rs.getString("backup_key"),
                    createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
                    droppedAt = rs.getObject("dropped_at", OffsetDateTime::class.java),
                )
            }
    }
}
