package kr.co.gscode.management.metrics.service

import kr.co.gscode.management.app.client.DeploymentInfoClient
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.metrics.client.PrometheusClient
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.MetricsPointResponse
import kr.co.gscode.management.metrics.dto.PodMetricsResponse
import kr.co.gscode.management.metrics.dto.ResourceLimitsResponse
import kr.co.gscode.management.metrics.dto.ServiceMetricsResponse
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 앱 환경의 성능 지표(TPS·평균 응답 시간·CPU·메모리)를 Prometheus에서 조회합니다(OPS-03, 기능 명세서 9.1.6).
 *
 * - 지표는 Prometheus가 앱 주소의 `/actuator/prometheus`에서 수집한 Spring Boot 기본 지표이고, 수집 대상 목록이 붙인 라벨(`app_id`, `env`)로 고릅니다.
 * - pod별 값(`sum by (pod)`)과, 그 값을 더한 앱 합계를 함께 줍니다. 앱 합계의 평균 응답 시간은 전체 요청 기준(응답 시간 합 ÷ 요청 수 합)입니다.
 * - 앱 주소로 수집하면 매번 아무 pod나 응답해서 pod마다 수집이 띄엄띄엄 들어옵니다. 그래서 창 안의 비율(`rate`)·평균(`avg_over_time`)을 씁니다.
 * - 기간은 조회한 순간(초 단위)까지입니다. 끝 시각을 점 간격에 맞춰 내리면, 화면이 30초마다 다시 불러와도 24h·7d의 마지막 점이
 *   5분·30분마다만 바뀝니다.
 * - pod 하나의 상한(`limits`)은 배포 플랫폼에 묻고, 실패하면 그 값만 null입니다.
 * - Prometheus·배포 플랫폼을 기다리는 동안 DB 연결을 잡지 않도록 트랜잭션을 두지 않습니다.
 */
@Service
class ServiceMetricsService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val prometheusClient: PrometheusClient,
    private val deploymentInfoClient: DeploymentInfoClient,
    private val clock: Clock,
) {
    /**
     * 앱 환경의 성능 지표를 조회한다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     * @param range 조회 범위
     * @return 점 간격마다의 성능 지표
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 관리자·승인자가 아닐 때 (403, ERR-COMMON-03),
     *   앱이 없을 때 (404, ERR-PROJ-01), 백엔드가 없는 앱이거나 배포가 없는 환경일 때 (400, ERR-COMMON-01),
     *   Prometheus 조회가 실패했을 때 (502, ERR-COMMON-07)
     */
    fun metrics(
        projectId: Long,
        env: AppEnv,
        range: MetricsRange,
    ): ServiceMetricsResponse {
        currentMemberService.requireRole(MemberRole.ADMIN, MemberRole.REVIEWER)
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (app.type !in BACKEND_TYPES) throw BusinessException(ErrorCode.INVALID_REQUEST)
        if ((if (env == AppEnv.DEV) app.developImageName else app.deployImageName) == null) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("env", "배포가 없는 환경입니다.")))
        }

        // 네 질의는 같은 시작·끝을 써서 같은 시각에 점을 찍습니다. Prometheus는 초 단위로 받으므로 초 아래는 버립니다.
        val end = Instant.ofEpochSecond(clock.instant().epochSecond)
        val start = end.minus(range.duration)
        val selector = """app_id="$projectId",env="${env.name}""""
        val requestFilter = """$selector,uri!~"/actuator.*""""
        val window = "${range.window.toMinutes()}m"

        // pod 이름 → 시각별 값. pod 태그가 없는 앱이면 이름이 null인 시계열 하나입니다.
        fun query(promql: String): Map<String?, Map<Instant, Double>> =
            prometheusClient.queryRange(promql, start, end, range.step).associate { it.labels[POD_LABEL] to it.values }

        val metrics =
            PodMetrics(
                requests = query("sum by (pod) (rate(http_server_requests_seconds_count{$requestFilter}[$window]))"),
                requestSeconds = query("sum by (pod) (rate(http_server_requests_seconds_sum{$requestFilter}[$window]))"),
                cpuCores =
                    query(
                        "sum by (pod) (avg_over_time(process_cpu_usage{$selector}[$window]) * " +
                            "avg_over_time(system_cpu_count{$selector}[$window]))",
                    ),
                memoryBytes = query("sum by (pod) (avg_over_time(jvm_memory_used_bytes{$selector}[$window]))"),
            )
        val times = generateSequence(start) { it.plus(range.step) }.takeWhile { !it.isAfter(end) }.toList()
        val pods = metrics.pods().sortedWith(nullsLast(naturalOrder()))
        val limits = deploymentInfoClient.find(listOf(projectId))[projectId]?.limits
        return ServiceMetricsResponse(
            env = env,
            range = range.param,
            limits = limits?.let { ResourceLimitsResponse(it.cpuMillicores, it.memoryMiB) },
            points = times.map { metrics.point(it, pods) },
            pods = pods.map { pod -> PodMetricsResponse(pod, times.map { metrics.point(it, listOf(pod)) }) },
        )
    }

    /** 네 질의의 pod별 결과입니다. [point]는 주어진 pod들의 값을 더해 한 시각의 점을 만듭니다. */
    private inner class PodMetrics(
        val requests: Map<String?, Map<Instant, Double>>,
        val requestSeconds: Map<String?, Map<Instant, Double>>,
        val cpuCores: Map<String?, Map<Instant, Double>>,
        val memoryBytes: Map<String?, Map<Instant, Double>>,
    ) {
        fun pods(): Set<String?> = requests.keys + requestSeconds.keys + cpuCores.keys + memoryBytes.keys

        fun point(
            at: Instant,
            pods: Collection<String?>,
        ): MetricsPointResponse {
            val requestsPerSecond = sumAt(requests, pods, at)
            val seconds = sumAt(requestSeconds, pods, at)
            return MetricsPointResponse(
                at = OffsetDateTime.ofInstant(at, clock.zone),
                requestsPerSecond = requestsPerSecond?.let { (it * 100).roundToLong() / 100.0 },
                avgResponseMs =
                    if (requestsPerSecond != null && requestsPerSecond > 0 && seconds != null) {
                        (seconds / requestsPerSecond * 10_000).roundToLong() / 10.0
                    } else {
                        null
                    },
                cpuMillicores = sumAt(cpuCores, pods, at)?.let { (it * 1000).roundToInt() },
                memoryMiB = sumAt(memoryBytes, pods, at)?.let { (it / BYTES_PER_MIB).roundToInt() },
            )
        }

        // 값이 있는 pod만 더합니다. 한 pod도 값이 없으면 null입니다.
        private fun sumAt(
            series: Map<String?, Map<Instant, Double>>,
            pods: Collection<String?>,
            at: Instant,
        ): Double? = pods.mapNotNull { series[it]?.get(at) }.takeIf { it.isNotEmpty() }?.sum()
    }

    private companion object {
        /** JVM 지표를 내보내는 백엔드가 있는 앱 타입 */
        val BACKEND_TYPES = setOf(AppType.FE_BE, AppType.FE_BE_DB)

        /** 앱 템플릿이 지표에 붙이는 pod 이름 태그(`management.metrics.tags.pod`) */
        const val POD_LABEL = "pod"
        const val BYTES_PER_MIB = 1024.0 * 1024.0
    }
}
