package kr.co.gscode.management.health.repository

import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthCheckTarget
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/**
 * 헬스체크 대상을 조회합니다(기능 명세서 9.1.4). 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)의 배포가 있는 환경 중에서,
 * 가동 중(`DEVELOPING`·`OPERATING`)이고 진행 중 작업이 없거나, 재시작·복구 작업 중인 앱이 대상입니다.
 *
 * - 중지 작업 중에는 서빙을 막는 동안의 실패가 장애로 보이지 않게 검사하지 않습니다.
 * - 재시작·복구 작업 중에는 저장 상태가 `STOPPED`·`ARCHIVED`여도 기동을 확인해야 하므로 검사합니다.
 * - 진행 중 작업은 정리(B)와 같은 DB 함수 `ops_app_current_operation`으로 판단합니다.
 */
@Repository
class HealthCheckTargetRepository(
    private val jdbcClient: JdbcClient,
) {
    /**
     * 헬스체크 대상을 조회한다.
     *
     * @return 앱 ID, 환경 순으로 정렬한 대상
     */
    fun findTargets(): List<HealthCheckTarget> =
        jdbcClient
            .sql(
                """
                SELECT a.app_id, a.domain, e.env, o.operation IS NOT NULL AS operation_in_progress
                FROM app a
                CROSS JOIN LATERAL (SELECT ops_app_current_operation(a.app_id) AS operation) o
                CROSS JOIN LATERAL (VALUES ('DEV', a.develop_image_name), ('PROD', a.deploy_image_name)) AS e (env, artifact)
                WHERE a.type IN ('FE_BE', 'FE_BE_DB')
                  AND e.artifact IS NOT NULL
                  AND (
                    (a.status IN ('DEVELOPING', 'OPERATING') AND o.operation IS NULL)
                    OR o.operation IN ('RESTART', 'RESTORE')
                  )
                ORDER BY a.app_id, e.env
                """.trimIndent(),
            ).query { rs, _ ->
                HealthCheckTarget(
                    appId = rs.getLong("app_id"),
                    env = AppEnv.valueOf(rs.getString("env")),
                    domain = rs.getString("domain"),
                    operationInProgress = rs.getBoolean("operation_in_progress"),
                )
            }.list()
}
