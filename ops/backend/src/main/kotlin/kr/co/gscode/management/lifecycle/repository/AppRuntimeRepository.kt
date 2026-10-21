package kr.co.gscode.management.lifecycle.repository

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.domain.AppRuntime
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/**
 * 정리 절차가 읽고 쓰는 앱·공개 요청·데이터 권한 행. 운영 관리가 직접 바꿀 수 있는 것은 정리 단계의 `app.status`와
 * `app_data_source.granted_at`뿐이다(기능 명세서 9.4.4). 상태는 앱 행 잠금 안에서만 바꾼다.
 */
@Repository
class AppRuntimeRepository(
    private val jdbcClient: JdbcClient,
) {
    /**
     * 앱의 타입과 배포된 환경을 조회한다.
     *
     * @param appId 앱 ID
     * @return 앱 정보. 앱이 없으면 null
     */
    fun find(appId: Long): AppRuntime? =
        jdbcClient
            .sql("SELECT type::text, develop_image_name, deploy_image_name FROM app WHERE app_id = :appId")
            .param("appId", appId)
            .query { rs, _ ->
                AppRuntime(
                    appId = appId,
                    type = AppType.valueOf(rs.getString("type")),
                    environments =
                        setOfNotNull(
                            AppEnv.DEV.takeIf { rs.getString("develop_image_name") != null },
                            AppEnv.PROD.takeIf { rs.getString("deploy_image_name") != null },
                        ),
                )
            }.optional()
            .orElse(null)

    /**
     * 승인 대기 중인 공개 요청이 있는지 확인한다.
     *
     * @param appId 앱 ID
     * @return 있으면 true
     */
    fun hasPendingReview(appId: Long): Boolean =
        jdbcClient
            .sql("SELECT EXISTS (SELECT 1 FROM publish_request WHERE app_id = :appId AND status = 'PENDING')")
            .param("appId", appId)
            .query(Boolean::class.java)
            .single()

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
     * 중지·보관 상태이고 진행 중 작업이 없으며 배포가 있는 앱을 조회한다. 서빙 정합화 대상이다.
     *
     * @return 앱 ID
     */
    fun findStoppedAppIds(): List<Long> =
        jdbcClient
            .sql(
                """
                SELECT app_id FROM app
                WHERE status IN ('STOPPED', 'ARCHIVED')
                  AND (develop_image_name IS NOT NULL OR deploy_image_name IS NOT NULL)
                  AND ops_app_current_operation(app_id) IS NULL
                ORDER BY app_id
                """.trimIndent(),
            ).query { rs, _ -> rs.getLong("app_id") }
            .list()
}
