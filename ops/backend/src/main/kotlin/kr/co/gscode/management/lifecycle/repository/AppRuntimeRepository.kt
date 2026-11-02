package kr.co.gscode.management.lifecycle.repository

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import kr.co.gscode.management.lifecycle.domain.AppSummary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 정리 절차와 정리 화면이 읽고 쓰는 앱·공개 요청·데이터 권한 행. 운영 관리가 직접 바꿀 수 있는 것은 정리 단계의 `app.status`,
 * `app.expires_at`, `app_data_source.granted_at`뿐이다(기능 명세서 9.4.4). 상태는 앱 행 잠금 안에서만 바꾼다.
 */
@Repository
class AppRuntimeRepository(
    private val jdbcClient: JdbcClient,
) {
    /** 아직 회수되지 않은 앱 DB가 있는지 확인한다. 재시도 백업은 별도로 조회한다. */
    fun hasAppDatabase(appId: Long): Boolean =
        jdbcClient
            .sql("SELECT EXISTS (SELECT 1 FROM app_database WHERE app_id = :id AND status = 'ACTIVE')")
            .param("id", appId)
            .query(Boolean::class.java)
            .single()

    /** 마지막 중단 작업의 백업이다. 과거 재시작 뒤의 백업은 다시 쓰지 않는다. */
    fun findStoppedBackupKey(appId: Long): String? =
        jdbcClient
            .sql(
                "SELECT CASE WHEN event_type = 'STOPPED' AND backup_key LIKE 'stopped/%' THEN backup_key END " +
                    "FROM lifecycle_event WHERE app_id = :id AND event_type IN ('STOPPED', 'RESTORED') ORDER BY lifecycle_event_id DESC LIMIT 1",
            ).param("id", appId)
            .query(String::class.java)
            .list()
            .firstOrNull()

    /**
     * 앱의 타입과 배포된 환경을 조회한다.
     *
     * @param appId 앱 ID
     * @return 앱 정보. 앱이 없으면 null
     */
    fun find(appId: Long): AppRuntime? =
        jdbcClient
            .sql("SELECT app_id, type::text, develop_image_name, deploy_image_name FROM app WHERE app_id = :appId")
            .param("appId", appId)
            .query { rs, _ -> rs.toRuntime() }
            .optional()
            .orElse(null)

    /**
     * 앱들의 이름·타입·환경·담당자를 조회한다.
     *
     * @param appIds 앱 ID
     * @return 있는 앱의 정보. 없는 ID는 빠짐
     */
    fun findSummaries(appIds: Collection<Long>): List<AppSummary> {
        if (appIds.isEmpty()) return emptyList()
        return jdbcClient
            .sql(
                """
                SELECT a.app_id, a.name, a.type::text, a.develop_image_name, a.deploy_image_name,
                       m.member_id, m.name AS owner_name, m.employee_no, m.department, m.status::text AS owner_status
                FROM app a
                JOIN member m ON m.member_id = a.owner_id
                WHERE a.app_id IN (:appIds)
                """.trimIndent(),
            ).param("appIds", appIds)
            .query { rs, _ ->
                AppSummary(
                    name = rs.getString("name"),
                    runtime = rs.toRuntime(),
                    owner =
                        AppSummary.Owner(
                            memberId = rs.getLong("member_id"),
                            name = rs.getString("owner_name"),
                            retired = rs.getString("owner_status") == "INACTIVE",
                            employeeNo = rs.getString("employee_no"),
                            department = rs.getString("department"),
                        ),
                )
            }.list()
    }

    /**
     * 끝나지 않은 공개 요청(승인 대기 `PENDING`, 승인 뒤 앱 DB 전환 중 `PROMOTING`)의 상태를 조회한다. 앱마다 하나뿐이다(`uk_publish_request_app_pending`).
     *
     * @param appId 앱 ID
     * @return `PENDING`·`PROMOTING`. 없으면 null
     */
    fun findOpenReviewStatus(appId: Long): String? =
        jdbcClient
            .sql("SELECT status::text FROM publish_request WHERE app_id = :appId AND status IN ('PENDING', 'PROMOTING')")
            .param("appId", appId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    /**
     * 앱의 데이터 권한을 회수한 것으로 기록한다. 행은 남기고 `granted_at`만 비운다(9.3.6).
     *
     * @param appId 앱 ID
     */
    fun revokeDataAccess(appId: Long) {
        jdbcClient
            .sql("UPDATE app_data_source SET granted_at = NULL WHERE app_id = :appId AND granted_at IS NOT NULL")
            .param("appId", appId)
            .update()
    }

    /**
     * 회수했던 데이터 권한을 다시 부여한 것으로 기록한다(9.3.10). 가장 최근 승인된 공개 요청의 데이터 소스 중 `granted_at`이 빈 것만 지금 시각으로 채운다.
     *
     * `granted_at`이 비어 있는 행에는 중지 때 회수한 것과, 공개 승인 전이라 아직 권한을 받지 않은 것(등록만 한 데이터 소스)이 섞여 있다.
     * 배포 플랫폼은 공개 승인 때 앱의 데이터 소스를 승인된 요청의 것과 같게 맞추고 권한을 주므로, 승인된 요청에 든 것만 회수됐던 권한이다.
     * 공개 승인을 받은 적이 없는 앱은 다시 부여할 권한이 없다.
     *
     * @param appId 앱 ID
     */
    fun grantDataAccess(appId: Long) {
        jdbcClient
            .sql(
                """
                UPDATE app_data_source SET granted_at = now()
                WHERE app_id = :appId
                  AND granted_at IS NULL
                  AND data_source_id IN (
                    SELECT prds.data_source_id
                    FROM publish_request_data_source prds
                    WHERE prds.publish_request_id = (
                      SELECT publish_request_id FROM publish_request
                      WHERE app_id = :appId AND status = 'APPROVED'
                      ORDER BY publish_request_id DESC
                      LIMIT 1
                    )
                  )
                """.trimIndent(),
            ).param("appId", appId)
            .update()
    }

    /**
     * 사용 기한(`expires_at`)을 바꾼다. 앱 행을 잠근 트랜잭션 안에서만 부른다.
     *
     * @param appId 앱 ID
     * @param expiresAt 새 사용 기한
     */
    fun updateExpiresAt(
        appId: Long,
        expiresAt: OffsetDateTime,
    ) {
        jdbcClient
            .sql("UPDATE app SET expires_at = :expiresAt WHERE app_id = :appId")
            .param("expiresAt", expiresAt)
            .param("appId", appId)
            .update()
    }

    /**
     * 앱 상태를 바꾼다. 앱 행을 잠근 트랜잭션 안에서만 부른다.
     *
     * @param appId 앱 ID
     * @param status 새 상태
     */
    fun updateStatus(
        appId: Long,
        status: AppStatus,
    ) {
        jdbcClient
            .sql("UPDATE app SET status = CAST(:status AS app_status) WHERE app_id = :appId")
            .param("status", status.name)
            .param("appId", appId)
            .update()
    }

    /**
     * 이번 중단 뒤에 앞선 비활성화 시도가 만든 백업을 조회한다(기능 명세서 9.3.9). 데이터 삭제가 실패해 다시 비활성화할 때,
     * 이미 일부를 지운 데이터로 새 백업을 만들지 않고 이 백업을 쓴다. 재시작했다가 다시 중단했거나 백업으로 복구했으면 그 뒤의 기록만 본다.
     *
     * @param appId 앱 ID
     * @return 백업 S3 키. 없으면 null
     */
    fun findDisposeBackupSinceStop(appId: Long): String? =
        jdbcClient
            .sql(
                """
                SELECT e.backup_key FROM lifecycle_event e
                WHERE e.app_id = :appId AND e.event_type = 'DISPOSE_FAILED' AND e.backup_key IS NOT NULL
                  AND e.lifecycle_event_id > COALESCE(
                    (SELECT max(s.lifecycle_event_id) FROM lifecycle_event s WHERE s.app_id = :appId AND s.event_type IN ('STOPPED', 'RESTORED')), 0)
                ORDER BY e.lifecycle_event_id DESC
                LIMIT 1
                """.trimIndent(),
            ).param("appId", appId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    /**
     * 폐기 백업을 만든 날(KST)을 조회한다. 그 키를 처음 남긴 폐기 기록의 날짜이고, 다시 폐기해 앞선 시도의 백업을 쓰면 그 시도의 날이다.
     *
     * @param appId 앱 ID
     * @param backupKey 백업 S3 키
     * @return 백업을 만든 날. 이번 작업에서 만들어 아직 기록이 없으면 null
     */
    fun findBackupMadeOn(
        appId: Long,
        backupKey: String,
    ): LocalDate? =
        jdbcClient
            .sql(
                """
                SELECT ops_kst_date(min(e.created_at)) FROM lifecycle_event e
                WHERE e.app_id = :appId AND e.backup_key = :backupKey AND e.event_type IN ('DISPOSE_FAILED', 'DISPOSED')
                """.trimIndent(),
            ).param("appId", appId)
            .param("backupKey", backupKey)
            .query(LocalDate::class.java)
            .list()
            .firstOrNull()

    /**
     * 마지막 비활성화(`DISPOSED`) 기록의 백업 S3 키를 조회한다. 백업 복구(9.3.12)가 이 백업을 되살린다.
     *
     * @param appId 앱 ID
     * @return 백업 S3 키. 비활성화 기록이 없거나 백업할 데이터가 없던 앱이면 null
     */
    fun findDisposedBackupKey(appId: Long): String? =
        jdbcClient
            .sql(
                """
                SELECT e.backup_key FROM lifecycle_event e
                WHERE e.app_id = :appId AND e.event_type = 'DISPOSED'
                ORDER BY e.lifecycle_event_id DESC
                LIMIT 1
                """.trimIndent(),
            ).param("appId", appId)
            .query(String::class.java)
            .list()
            .firstOrNull()

    /**
     * 비활성이 아닌 다른 앱이 이 앱과 같은 이름이나 도메인을 쓰는지 확인한다. 쓰면 복구해 상태를 바꿀 때 UNIQUE 제약에 막힌다.
     * 배포 플랫폼은 복구할 수 있는 앱의 이름·도메인을 다른 앱에 주지 않지만, 그 규칙 전에 만든 앱이 있을 수 있다.
     *
     * @param appId 앱 ID
     */
    fun isNameOrDomainTaken(appId: Long): Boolean =
        jdbcClient
            .sql(
                """
                SELECT EXISTS (
                  SELECT 1 FROM app a JOIN app o ON o.app_id <> a.app_id AND (o.name = a.name OR o.domain = a.domain)
                  WHERE a.app_id = :appId AND o.status <> 'DISPOSED'
                )
                """.trimIndent(),
            ).param("appId", appId)
            .query(Boolean::class.java)
            .single()

    /** 배포 산출물이 있는 환경을 앱의 환경으로 본다(기능 명세서 0.4). */
    private fun ResultSet.toRuntime(): AppRuntime =
        AppRuntime(
            appId = getLong("app_id"),
            type = AppType.valueOf(getString("type")),
            environments =
                setOfNotNull(
                    AppEnv.DEV.takeIf { getString("develop_image_name") != null },
                    AppEnv.PROD.takeIf { getString("deploy_image_name") != null },
                ),
        )
}
