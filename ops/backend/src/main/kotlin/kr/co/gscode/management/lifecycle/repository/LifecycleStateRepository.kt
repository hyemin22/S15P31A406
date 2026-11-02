package kr.co.gscode.management.lifecycle.repository

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.OperationStatus
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.domain.StageCounts
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 파생 상태·진행 중 작업 조회와 앱 행 잠금. 판정 규칙은 DB 함수 `ops_app_lifecycle`·`ops_app_running_operation`(common/db/schema.sql)에 두고,
 * 여기서는 호출과 변환만 합니다. 다른 기능이 목록 SQL에서 비활성·심사 중으로 거르거나 정렬할 때도 같은 함수를 조인합니다.
 *
 * SQL로 직접 읽으므로, 같은 트랜잭션에서 JPA로 바꾸고 아직 flush하지 않은 값은 보이지 않습니다. 판정 전에 바꾼 값이 있으면 먼저 flush합니다.
 */
@Repository
class LifecycleStateRepository(
    private val jdbcClient: JdbcClient,
) {
    /** 일별 동기화 전인 오늘 접속도 자동 중단 직전에 확인한다. */
    fun hasRecentAccess(
        appId: Long,
        today: LocalDate,
    ): Boolean =
        jdbcClient
            .sql(
                "SELECT EXISTS (SELECT 1 FROM app_daily_access a JOIN member m ON m.member_id = a.member_id " +
                    "WHERE a.app_id = :id AND a.access_date BETWEEN :since AND :today AND m.role NOT IN ('ADMIN','REVIEWER'))",
            ).param("id", appId)
            .param("since", today.minusDays(29))
            .param("today", today)
            .query(Boolean::class.java)
            .single()

    /** 오늘(KST) 자동 중단(수행자 없는 `STOP_STARTED`)을 이미 시작했는지 확인한다. 배치가 같은 날 다시 돌아도 실패한 자동 중단은 다음 날 다시 시도한다. */
    fun autoStopStartedOn(
        appId: Long,
        today: LocalDate,
    ): Boolean =
        jdbcClient
            .sql(
                "SELECT EXISTS (SELECT 1 FROM lifecycle_event WHERE app_id = :id AND event_type = 'STOP_STARTED' " +
                    "AND actor_id IS NULL AND ops_kst_date(created_at) = :today)",
            ).param("id", appId)
            .param("today", today)
            .query(Boolean::class.java)
            .single()

    /**
     * 앱들의 파생 상태를 조회한다.
     *
     * @param appIds 조회할 앱 ID
     * @param today KST 기준 오늘
     * @return 있는 앱의 파생 상태. 없는 ID는 빠짐
     */
    fun findByAppIds(
        appIds: Collection<Long>,
        today: LocalDate,
    ): List<LifecycleState> {
        if (appIds.isEmpty()) return emptyList()
        return jdbcClient
            .sql("SELECT * FROM ops_app_lifecycle(:today) WHERE app_id IN (:appIds)")
            .param("today", today)
            .param("appIds", appIds)
            .query { rs, _ -> rs.toLifecycleState() }
            .list()
    }

    /**
     * 폐기되지 않은 앱 모두의 파생 상태를 조회한다. 00:30 정리 배치가 단계별 대상을 고를 때 쓴다.
     *
     * @param today KST 기준 오늘
     * @return 앱 ID 순서의 파생 상태
     */
    fun findUndisposed(today: LocalDate): List<LifecycleState> =
        jdbcClient
            .sql("SELECT * FROM ops_app_lifecycle(:today) WHERE status <> 'DISPOSED' ORDER BY app_id")
            .param("today", today)
            .query { rs, _ -> rs.toLifecycleState() }
            .list()

    /**
     * 삭제 예고(9.3.8) 대상을 조회한다. 중단 앱(지난 보관 포함)과 복구 기한이 남은 이전 비활성 앱이 모두 들어간다.
     *
     * @param today KST 기준 오늘
     * @return 앱 ID 순서의 파생 상태
     */
    fun findDisposeNoticeDue(today: LocalDate): List<LifecycleState> =
        jdbcClient
            .sql("SELECT * FROM ops_app_lifecycle(:today) WHERE dispose_notice_due ORDER BY app_id")
            .param("today", today)
            .query { rs, _ -> rs.toLifecycleState() }
            .list()

    /**
     * 최종 정리(9.3.14) 후보를 조회한다. 복구할 수 있는 비활성 앱 중 백업 삭제일이 오늘이거나 지난 앱이다.
     * 진행 중인 작업은 [LifecycleState.purgeDue]로 거른다.
     *
     * @param today KST 기준 오늘
     * @return 앱 ID 순서의 파생 상태
     */
    fun findPurgeDue(today: LocalDate): List<LifecycleState> =
        jdbcClient
            .sql("SELECT * FROM ops_app_lifecycle(:today) WHERE restorable AND next_stage_on <= :today ORDER BY app_id")
            .param("today", today)
            .query { rs, _ -> rs.toLifecycleState() }
            .list()

    /**
     * 정리 단계에 있는 앱의 파생 상태를 한 페이지 조회한다(정리 현황 LC-01).
     * 남은 일수 적은 순(다음 단계 예정일이 없으면 뒤)이고, 폐기는 폐기일 최신순이다.
     *
     * @param stage 비활성·중지·폐기 중 하나(지난 보관 앱은 보관)
     * @param today KST 기준 오늘
     * @param offset 건너뛸 행 수
     * @param limit 가져올 행 수
     * @return 그 단계의 앱 파생 상태
     */
    fun findByStage(
        stage: Stage,
        today: LocalDate,
        offset: Long,
        limit: Int,
    ): List<LifecycleState> {
        val order = if (stage == Stage.DISPOSED) "entered_on DESC, app_id DESC" else "next_stage_on ASC NULLS LAST, app_id"
        return jdbcClient
            .sql("SELECT * FROM ops_app_lifecycle(:today) WHERE ${stageCondition(stage)} ORDER BY $order LIMIT :limit OFFSET :offset")
            .param("today", today)
            .param("stage", stage.name)
            .param("limit", limit)
            .param("offset", offset)
            .query { rs, _ -> rs.toLifecycleState() }
            .list()
    }

    /**
     * 정리 단계에 있는 앱 수를 센다.
     *
     * @param stage 비활성·중지·폐기 중 하나(지난 보관 앱은 보관)
     * @param today KST 기준 오늘
     * @return 앱 수
     */
    fun countByStage(
        stage: Stage,
        today: LocalDate,
    ): Long =
        jdbcClient
            .sql("SELECT count(*) FROM ops_app_lifecycle(:today) WHERE ${stageCondition(stage)}")
            .param("today", today)
            .param("stage", stage.name)
            .query(Long::class.java)
            .single()

    /** 미접속은 파생 상태로, 중단·삭제는 저장 상태로 고른다. 중단에는 이전 보관(ARCHIVED) 앱도 넣는다. */
    private fun stageCondition(stage: Stage): String {
        require(stage != Stage.ACTIVE) { "정리 단계가 아닙니다: $stage" }
        return when (stage) {
            Stage.INACTIVE -> "inactive"
            Stage.STOPPED -> "status IN ('STOPPED', 'ARCHIVED')"
            else -> "status::text = :stage"
        }
    }

    /**
     * 정리 단계별 앱 수를 센다.
     *
     * @param today KST 기준 오늘
     * @return 단계별 앱 수
     */
    fun countStages(today: LocalDate): StageCounts =
        jdbcClient
            .sql(
                """
                SELECT count(*) FILTER (WHERE status <> 'DISPOSED') AS total,
                       count(*) FILTER (WHERE status IN ('DEVELOPING', 'OPERATING') AND NOT inactive) AS running,
                       count(*) FILTER (WHERE status IN ('DEVELOPING', 'OPERATING') AND NOT inactive AND reviewing) AS running_reviewing,
                       count(*) FILTER (WHERE inactive) AS inactive,
                       count(*) FILTER (WHERE status = 'STOPPED') AS stopped,
                       count(*) FILTER (WHERE status = 'ARCHIVED') AS archived
                FROM ops_app_lifecycle(:today)
                """.trimIndent(),
            ).param("today", today)
            .query { rs, _ ->
                StageCounts(
                    total = rs.getInt("total"),
                    running = rs.getInt("running"),
                    runningReviewing = rs.getInt("running_reviewing"),
                    inactive = rs.getInt("inactive"),
                    stopped = rs.getInt("stopped"),
                    archived = rs.getInt("archived"),
                )
            }.single()

    /**
     * 앱 행을 잠그고(`SELECT … FOR UPDATE`) 상태를 읽는다. 트랜잭션이 끝날 때까지 같은 앱의 다른 쓰기는 기다린다.
     *
     * @param appId 잠글 앱 ID
     * @return 앱 상태. 앱이 없으면 null
     */
    fun lockApp(appId: Long): AppStatus? =
        jdbcClient
            .sql("SELECT status::text FROM app WHERE app_id = :appId FOR UPDATE")
            .param("appId", appId)
            .query(String::class.java)
            .optional()
            .orElse(null)
            ?.let(AppStatus::valueOf)

    /**
     * 앱에 진행 중인 작업을 조회한다.
     *
     * @param appId 앱 ID
     * @return 진행 중인 작업. 없으면 null
     */
    fun findCurrentOperation(appId: Long): Operation? =
        jdbcClient
            .sql("SELECT ops_app_current_operation(:appId)")
            .param("appId", appId)
            .query(String::class.java)
            .optional()
            .orElse(null)
            ?.let(Operation::valueOf)

    /**
     * 진행 중인 작업을 모두 조회한다. 먼저 시작한 작업부터 돌려준다.
     *
     * @return 앱마다 최대 한 건의 진행 중 작업
     */
    fun findRunningOperations(): List<RunningOperation> =
        jdbcClient
            .sql("SELECT r.* FROM app a CROSS JOIN LATERAL ops_app_running_operation(a.app_id) r ORDER BY r.lifecycle_event_id")
            .query { rs, _ -> rs.toRunningOperation() }
            .list()

    /**
     * 앱에 진행 중인 작업을 시작 기록과 함께 조회한다.
     *
     * @param appId 앱 ID
     * @return 진행 중인 작업. 없으면 null
     */
    fun findRunningOperation(appId: Long): RunningOperation? =
        jdbcClient
            .sql("SELECT * FROM ops_app_running_operation(:appId)")
            .param("appId", appId)
            .query { rs, _ -> rs.toRunningOperation() }
            .optional()
            .orElse(null)

    private fun ResultSet.toRunningOperation(): RunningOperation {
        val startedType = LifecycleEventType.valueOf(getString("event_type"))
        return RunningOperation(
            appId = getLong("app_id"),
            operation = Operation.entries.single { it.started == startedType },
            startedEventId = getLong("lifecycle_event_id"),
            actorId = longOrNull("actor_id"),
            reason = getString("detail"),
            startedAt = requireTime("created_at"),
        )
    }

    private fun ResultSet.toLifecycleState(): LifecycleState =
        LifecycleState(
            appId = getLong("app_id"),
            status = AppStatus.valueOf(getString("status")),
            reviewing = getBoolean("reviewing"),
            inactive = getBoolean("inactive"),
            detectedOn = date("detected_on"),
            notifiedOn = date("notified_on"),
            respondUntil = date("respond_until"),
            adminNotified = getBoolean("admin_notified"),
            autoStopTarget = getBoolean("auto_stop_target"),
            autoStopHalted = getBoolean("auto_stop_halted"),
            enteredOn = date("entered_on"),
            nextStageOn = date("next_stage_on"),
            currentOperation =
                getString("current_operation")?.let {
                    LifecycleState.CurrentOperation(
                        operation = Operation.valueOf(it),
                        startedAt = requireTime("current_operation_started_at"),
                        actorId = longOrNull("current_operation_actor_id"),
                    )
                },
            lastOperation =
                getString("last_operation")?.let {
                    LifecycleState.LastOperation(
                        operation = Operation.valueOf(it),
                        status = OperationStatus.valueOf(getString("last_operation_status")),
                        failedStep = getString("last_operation_failed_step"),
                        detail = getString("last_operation_detail"),
                        finishedAt = requireTime("last_operation_finished_at"),
                    )
                },
            latestBackup =
                getString("latest_backup_key")?.let {
                    LifecycleState.Backup(key = it, createdAt = requireTime("latest_backup_at"))
                },
            backupTarget = BackupTarget.valueOf(getString("backup_target")),
            disposeNoticeDue = getBoolean("dispose_notice_due"),
            restorable = getBoolean("restorable"),
        )

    private fun ResultSet.date(column: String): LocalDate? = getObject(column, LocalDate::class.java)

    private fun ResultSet.longOrNull(column: String): Long? = getLong(column).takeUnless { wasNull() }

    private fun ResultSet.requireTime(column: String): OffsetDateTime =
        checkNotNull(getObject(column, OffsetDateTime::class.java)) { "$column 값이 없습니다" }
}
