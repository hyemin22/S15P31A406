package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** 재시작 성공 커밋 이후에만 백업을 지운다. S3 실패·프로세스 종료는 다음 주기에 재시도한다. */
@Component
class RestoredBackupCleanup(
    private val leader: LeaderElection,
    private val jdbc: JdbcClient,
    private val backup: AppBackup,
    private val events: LifecycleEventRecorder,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "60000")
    fun cleanup() {
        if (!leader.isLeader()) return
        val candidates =
            jdbc
                .sql(
                    "SELECT DISTINCT e.app_id, e.backup_key FROM lifecycle_event e " +
                        "WHERE e.backup_key LIKE 'stopped/%' AND (e.event_type = 'RESTARTED' OR " +
                        "(e.event_type = 'STOPPED' AND EXISTS (SELECT 1 FROM publish_request p JOIN app a ON a.app_id = p.app_id " +
                        "WHERE p.app_id = e.app_id AND p.status = 'APPROVED' AND p.closed_at > e.created_at " +
                        "AND a.status IN ('DEVELOPING','OPERATING')))) " +
                        "AND NOT EXISTS (SELECT 1 FROM lifecycle_event d WHERE d.app_id = e.app_id " +
                        "AND d.event_type = 'BACKUP_DELETED' AND d.backup_key = e.backup_key) LIMIT 100",
                ).query { rs, _ -> rs.getLong("app_id") to rs.getString("backup_key") }
                .list()
        candidates.forEach { (appId, key) ->
            try {
                backup.deleteRestored(appId, key)
                transactions.executeWithoutResult {
                    jdbc
                        .sql("SELECT app_id FROM app WHERE app_id = :id FOR UPDATE")
                        .param("id", appId)
                        .query(Long::class.java)
                        .single()
                    val recorded =
                        jdbc
                            .sql(
                                "SELECT EXISTS (SELECT 1 FROM lifecycle_event WHERE app_id = :id AND event_type = 'BACKUP_DELETED' AND backup_key = :key)",
                            ).param("id", appId)
                            .param("key", key)
                            .query(Boolean::class.java)
                            .single()
                    if (recorded) return@executeWithoutResult
                    events.record(appId, LifecycleEventType.BACKUP_DELETED, actorId = null, backupKey = key)
                }
            } catch (e: Exception) {
                log.error("복구한 중단 백업을 삭제하지 못했습니다. 다음 주기에 재시도합니다. appId={}", appId, e)
            }
        }
    }
}
