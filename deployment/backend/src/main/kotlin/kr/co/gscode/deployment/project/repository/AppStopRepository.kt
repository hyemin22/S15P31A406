package kr.co.gscode.deployment.project.repository

import kr.co.gscode.deployment.project.dto.ProjectDetailResponse
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 운영 관리가 중단한 앱의 중단 정보를 읽습니다(S15P31A406-399). 앱 상세(PROJ-02)가 담당자에게 중단 사유와 할 일을 보여 줄 때 씁니다.
 * 운영 관리 전용 테이블(`lifecycle_event`)과 공유 DB 함수(`ops_app_lifecycle`)를 읽기만 합니다.
 */
@Repository
class AppStopRepository(
    private val jdbc: JdbcTemplate,
) {
    /**
     * 마지막 중단(또는 백업 복구로 중단 상태가 된) 기록과 삭제 예정일입니다. 기록이 없으면 null입니다.
     * 관리자가 중단했거나 담당자가 운영을 중지했으면(S15P31A406-240) 중단을 시작할 때 적은 사유를 함께 줍니다. 자동 중단(미접속)·백업 복구는 사유가 없습니다.
     * 수행자가 지금 담당자이면 담당자가 중지한 것으로 봅니다.
     */
    fun find(appId: Long): ProjectDetailResponse.StopSummary? =
        jdbc
            .query(
                """
                SELECT s.event_type::text AS event_type, s.actor_id, s.actor_id = a.owner_id AS by_owner, s.created_at,
                       (SELECT x.detail FROM lifecycle_event x
                        WHERE x.app_id = s.app_id AND x.event_type = 'STOP_STARTED' AND x.lifecycle_event_id < s.lifecycle_event_id
                        ORDER BY x.lifecycle_event_id DESC LIMIT 1) AS reason,
                       (SELECT l.next_stage_on FROM ops_app_lifecycle(ops_kst_date(now())) l WHERE l.app_id = s.app_id) AS dispose_on
                FROM lifecycle_event s
                JOIN app a ON a.app_id = s.app_id
                WHERE s.app_id = ? AND s.event_type IN ('STOPPED', 'RESTORED')
                ORDER BY s.lifecycle_event_id DESC
                LIMIT 1
                """.trimIndent(),
                { rs, _ ->
                    val byActor = rs.getString("event_type") == "STOPPED" && rs.getObject("actor_id") != null
                    val byOwner = byActor && rs.getBoolean("by_owner")
                    ProjectDetailResponse.StopSummary(
                        stoppedAt = rs.getObject("created_at", OffsetDateTime::class.java),
                        byAdmin = byActor && !byOwner,
                        reason = rs.getString("reason").takeIf { byActor },
                        disposeOn = rs.getObject("dispose_on", LocalDate::class.java),
                        byOwner = byOwner,
                    )
                },
                appId,
            ).firstOrNull()
}
