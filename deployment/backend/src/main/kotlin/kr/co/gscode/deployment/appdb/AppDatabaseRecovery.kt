package kr.co.gscode.deployment.appdb

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 전환·롤백 실패 뒤 남은 쓰기 잠금과 RETIRED 백업을 서버 재시작 후에도 회수한다. */
@Component
class AppDatabaseRecovery(
    private val provider: AppDatabaseService,
    private val repository: AppDatabaseRepository,
    private val coordinator: AppGrantCoordinator,
    private val jdbc: JdbcTemplate,
    private val promotion: kr.co.gscode.deployment.approval.service.AppDatabasePromoter? = null,
    private val rollback: kr.co.gscode.deployment.rollback.ReleaseRollbacker? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "app-db-recovery").apply { isDaemon = true } }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        if (provider.isEnabled) {
            worker.scheduleWithFixedDelay({
                runCatching { recover() }.onFailure { log.error("앱 DB 복구 작업 조회 실패", it) }
            }, 60, 60, TimeUnit.SECONDS)
        }
    }

    fun recover() {
        if (!provider.isEnabled) return
        promotion?.retryPendingUnlocks()
        rollback?.retryPendingUnlocks()
        // 전환이 UNLOCK_WRITES에 머무르면 일반 복구는 건너뛰되, 반복 실패를 관리자에게 알린다.
        jdbc
            .queryForList(
                "SELECT r.app_id FROM app_db_recovery r WHERE r.unlock_needed AND (EXISTS " +
                    "(SELECT 1 FROM publish_request p WHERE p.app_id=r.app_id AND p.status='PROMOTING' " +
                    "AND p.promotion_step='UNLOCK_WRITES' AND p.promotion_step_at < now()-interval '1 minute') OR EXISTS " +
                    "(SELECT 1 FROM app_rollback b WHERE b.app_id=r.app_id AND b.status='IN_PROGRESS' " +
                    "AND b.step='UNLOCK_WRITES' AND b.step_at < now()-interval '1 minute'))",
                Long::class.java,
            ).filterNotNull()
            .forEach(::notifyFailure)
        repository.recoveryAppIds().forEach { appId ->
            try {
                coordinator.sync(appId) {
                    coordinator.withoutTransaction {
                        val pending =
                            jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM app_db_recovery WHERE app_id = ? AND unlock_needed)",
                                Boolean::class.java,
                                appId,
                            ) ==
                                true
                        if (pending) provider.unlockWrites(appId)
                        repository.findLive(appId).filter { it.status == AppDatabaseStatus.RETIRED }.forEach { provider.dropRetired(it.id) }
                        repository.completeUnlock(appId)
                    }
                }
            } catch (e: Exception) {
                log.error("앱 DB 복구·백업 실패. 다음 주기에 재시도합니다. appId={}", appId, e)
                jdbc.update("INSERT INTO app_db_recovery(app_id) VALUES (?) ON CONFLICT(app_id) DO NOTHING", appId)
                notifyFailure(appId)
            }
        }
    }

    private fun notifyFailure(appId: Long) {
        coordinator.independently {
            val notified = jdbc.update("UPDATE app_db_recovery SET notified_at = now() WHERE app_id = ? AND notified_at IS NULL", appId)
            if (notified == 1) {
                jdbc.update(
                    "INSERT INTO notification(recipient_id,title,content,url) SELECT member_id,?,?,? FROM member WHERE role = 'ADMIN' AND status = 'ACTIVE'",
                    "앱 DB 복구 확인 필요",
                    "쓰기 잠금 해제 또는 이전 공개 DB 백업을 완료하지 못했습니다. 자동 재시도 중이며 앱 상태와 서버 로그를 확인하세요.",
                    "/services/$appId",
                )
            }
        }
    }

    @PreDestroy
    fun close() {
        worker.shutdownNow()
    }
}
