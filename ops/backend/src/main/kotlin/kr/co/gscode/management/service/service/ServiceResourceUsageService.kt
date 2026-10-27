package kr.co.gscode.management.service.service

import kr.co.gscode.management.app.client.DeploymentInfoClient
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.client.PrometheusClient
import kr.co.gscode.management.service.dto.ServiceListItem
import org.springframework.stereotype.Service
import kotlin.math.roundToInt

/**
 * 앱 목록(OPS-01) 현재 페이지의 환경별 CPU·메모리 사용률을 채웁니다(기능 명세서 9.1.2, S15P31A406-207).
 *
 * - 사용률 = 5분 평균 ÷ pod 하나의 상한(배포 플랫폼 배포 정보). 메모리는 JVM 메모리 사용량입니다(성능 지표 OPS-03과 같음).
 * - 앱 하나는 pod 하나로 돌지만, 재배포 중처럼 잠깐 pod가 둘이면 더 높은 pod를 씁니다.
 * - 백엔드가 있는 가동 앱(개발·운영 중)만 대상이고, 정적 앱·`STOPPED` 이후는 null입니다.
 * - 페이지 앱들을 배포 플랫폼 호출 한 번과 Prometheus 질의 두 번(CPU·메모리)으로 가져옵니다. 앱 수에 비례해 늘지 않습니다.
 *   상한을 하나도 모르면 Prometheus를 부르지 않습니다.
 * - 어느 쪽이 실패해도 목록은 그대로 응답하고 그 값만 null입니다.
 * - 목록 조회 트랜잭션이 끝난 뒤 부르므로, 외부 시스템을 기다리는 동안 DB 연결을 잡지 않습니다.
 */
@Service
class ServiceResourceUsageService(
    private val prometheusClient: PrometheusClient,
    private val deploymentInfoClient: DeploymentInfoClient,
) {
    /**
     * 목록 행의 환경별 `cpuPercent`·`memoryPercent`를 채운 페이지를 돌려준다.
     *
     * @param page 앱 목록 한 페이지(최대 100행)
     */
    fun fill(page: PageResponse<ServiceListItem>): PageResponse<ServiceListItem> {
        val targets =
            page.data
                .filter { it.type in BACKEND_TYPES && it.status in RUNNING && it.environments.isNotEmpty() }
                .map { it.projectId }
                .toSet()
        if (targets.isEmpty()) return page
        // 묻지 않은 앱(정적 앱·중지된 앱)의 정보가 섞여 와도 쓰지 않습니다.
        val limits =
            deploymentInfoClient
                .find(targets)
                .filterKeys { it in targets }
                .mapValues { it.value.limits }
                .filterValues { it != null }
        if (limits.isEmpty()) return page

        val selector = """app_id=~"${limits.keys.joinToString("|")}""""
        val cpuCores =
            current(
                "max by (app_id, env) (sum by (app_id, env, pod) (avg_over_time(process_cpu_usage{$selector}[$WINDOW]) * " +
                    "avg_over_time(system_cpu_count{$selector}[$WINDOW])))",
            )
        val memoryBytes =
            current(
                "max by (app_id, env) (sum by (app_id, env, pod) (avg_over_time(jvm_memory_used_bytes{$selector}[$WINDOW])))",
            )

        return page.copy(
            data =
                page.data.map { item ->
                    val limit = limits[item.projectId] ?: return@map item
                    item.copy(
                        environments =
                            item.environments.map { env ->
                                val key = item.projectId to env.env
                                env.copy(
                                    cpuPercent = cpuCores[key]?.let { percent(it * 1000, limit.cpuMillicores) },
                                    memoryPercent = memoryBytes[key]?.let { percent(it, limit.memoryMiB.toDouble() * MIB) },
                                )
                            },
                    )
                },
        )
    }

    // 앱·환경별 현재 값입니다. Prometheus가 실패하면 비어 있습니다(클라이언트가 원인을 로그로 남김).
    private fun current(promql: String): Map<Pair<Long, AppEnv>, Double> =
        try {
            prometheusClient
                .query(promql)
                .mapNotNull { sample ->
                    val appId = sample.labels["app_id"]?.toLongOrNull()
                    val env = AppEnv.entries.firstOrNull { it.name == sample.labels["env"] }
                    if (appId == null || env == null) null else (appId to env) to sample.value
                }.toMap()
        } catch (e: BusinessException) {
            if (e.errorCode != ErrorCode.EXTERNAL_SYSTEM_FAILED) throw e
            emptyMap()
        }

    private fun percent(
        used: Double,
        limit: Number,
    ): Int? = limit.toDouble().takeIf { it > 0 }?.let { (used / it * 100).roundToInt() }

    private companion object {
        val BACKEND_TYPES = setOf(AppType.FE_BE, AppType.FE_BE_DB)
        val RUNNING = setOf(AppStatus.DEVELOPING, AppStatus.OPERATING)
        const val WINDOW = "5m"
        const val MIB = 1024.0 * 1024.0
    }
}
