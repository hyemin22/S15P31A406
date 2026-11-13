package kr.co.gscode.deployment.appdb

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 프로젝트 삭제(PROJ-09)가 요청 안에서 기다리지 않은 앱 Namespace를 이어서 지운다([AppLifecycleService.purgeForProjectDeletion], S15P31A406-350).
 * 최근 하루 안에 프로젝트 삭제로 지운 앱만 1분마다 다시 시도한다. Namespace 삭제는 이미 지웠으면 그대로 끝나므로 여러 번 불러도 같다.
 * 정리를 마친 앱은 다시 부르지 않는다. [AppPurgeResources.removeNamespace]는 부를 때마다 Argo CD Application 전체 목록을 받아,
 * 하루 동안 1분마다 부르면 앱 하나에 API 서버 응답이 하루 약 0.9GB 생겼다(S15P31A406-585). 기록은 이 pod의 메모리에만 두므로 재시작 뒤에는 한 번 더 확인한다.
 */
@Component
class PendingNamespaceCleanup(
    private val jdbc: JdbcTemplate,
    private val purgeResources: AppPurgeResources,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "namespace-cleanup").apply { isDaemon = true } }

    /** Namespace 정리를 마친 앱. 대상(최근 하루)에서 빠지면 함께 지워 계속 쌓이지 않는다. */
    private val removed = ConcurrentHashMap.newKeySet<Long>()

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        worker.scheduleWithFixedDelay({
            runCatching { cleanup() }.onFailure { log.error("앱 Namespace 정리 대상 조회 실패", it) }
        }, 60, 60, TimeUnit.SECONDS)
    }

    fun cleanup() {
        val targets =
            jdbc
                .queryForList(
                    "SELECT DISTINCT e.app_id FROM lifecycle_event e JOIN app a ON a.app_id = e.app_id " +
                        "WHERE a.status = 'DISPOSED' AND e.event_type = 'PURGED' AND e.detail = ? AND e.created_at > now() - interval '1 day'",
                    Long::class.java,
                    PROJECT_DELETION,
                ).filterNotNull()
        removed.retainAll(targets.toSet())
        targets
            .filterNot { it in removed }
            .forEach { appId ->
                try {
                    purgeResources.removeNamespace(appId)
                    removed += appId
                } catch (e: AppLifecyclePendingException) {
                    log.debug("앱 Namespace 정리를 기다립니다. appId={} reason={}", appId, e.reason)
                } catch (e: Exception) {
                    log.warn("앱 Namespace를 지우지 못했습니다. 다음 주기에 다시 시도합니다. appId={}", appId, e)
                }
            }
    }

    @PreDestroy
    fun close() {
        worker.shutdownNow()
    }

    companion object {
        /** 프로젝트 삭제·이관이 남기는 `PURGED` 기록의 `detail`([kr.co.gscode.deployment.project.service.ProjectService.delete]·`transfer`) */
        const val PROJECT_DELETION = "프로젝트 삭제"
    }
}
