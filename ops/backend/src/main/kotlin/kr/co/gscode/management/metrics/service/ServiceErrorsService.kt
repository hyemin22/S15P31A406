package kr.co.gscode.management.metrics.service

import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.metrics.client.LokiClient
import kr.co.gscode.management.metrics.client.PrometheusClient
import kr.co.gscode.management.metrics.domain.ErrorDataSource
import kr.co.gscode.management.metrics.domain.ErrorLogSource
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.ErrorCountPointResponse
import kr.co.gscode.management.metrics.dto.ErrorLogResponse
import kr.co.gscode.management.metrics.dto.ErrorsWarningResponse
import kr.co.gscode.management.metrics.dto.ServiceErrorsResponse
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.roundToLong

/**
 * 앱 환경의 오류(5xx 건수 추이와 최근 오류 로그)를 조회합니다(OPS-04, 기능 명세서 9.1.7).
 *
 * - 5xx 건수는 백엔드가 있는 앱만 Prometheus의 요청 지표(`http_server_requests_seconds_count`)에서 셉니다. 성능 지표(OPS-03)와 같은
 *   라벨(`app_id`, `env`)로 고르고, `/actuator` 요청(헬스체크·지표 수집)은 뺍니다.
 * - 점 하나의 건수는 창 안의 초당 5xx 비율에 점 간격을 곱한 값입니다. 앱 주소로 수집하면 pod마다 수집이 띄엄띄엄 들어와서,
 *   성능 지표와 같은 창(점 간격, 최소 2분)을 씁니다.
 * - 최근 오류 로그는 Loki에서 최신 50건을 가져옵니다. 앱 오류 로그를 Loki로 보내는 형식(미결 7)이 정해지기 전까지 로그 라벨을
 *   `app_id`·`env`·`level`·`source`(`FE`·`BE`)로 가정합니다.
 * - 건수와 로그 중 한쪽만 실패하면 실패한 쪽을 비우고 `warnings`로 알립니다. 조회한 쪽이 모두 실패하면 502입니다.
 * - 권한·앱 확인만 트랜잭션 안에서 하고, Prometheus·Loki를 기다리는 동안은 DB 연결을 잡지 않습니다.
 */
@Service
class ServiceErrorsService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val prometheusClient: PrometheusClient,
    private val lokiClient: LokiClient,
    private val transactionTemplate: TransactionTemplate,
    private val clock: Clock,
) {
    /**
     * 앱 환경의 5xx 건수 추이와 최근 오류 로그를 조회한다.
     *
     * @param projectId 앱 ID
     * @param env 환경
     * @param range 조회 범위
     * @return 5xx 건수 추이, 최근 오류 로그, 한쪽만 실패했을 때의 안내
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 관리자·승인자·담당자가 아닐 때 (403, ERR-COMMON-03),
     *   앱이 없을 때 (404, ERR-PROJ-01), 배포가 없는 환경일 때 (400, ERR-COMMON-01), 조회한 쪽이 모두 실패했을 때 (502, ERR-COMMON-07)
     */
    fun errors(
        projectId: Long,
        env: AppEnv,
        range: MetricsRange,
    ): ServiceErrorsResponse {
        val type = checkNotNull(transactionTemplate.execute { checkAccess(projectId, env) })

        // 성능 지표와 같은 시각에 점을 찍도록 끝 시각을 점 간격에 맞춥니다.
        val stepSeconds = range.step.seconds
        val end = Instant.ofEpochSecond(clock.instant().epochSecond / stepSeconds * stepSeconds)
        val start = end.minus(range.duration)
        val selector = """app_id="$projectId",env="${env.name}""""

        val hasBackend = type in BACKEND_TYPES
        val points = if (hasBackend) externalOrNull { errorCounts(selector, start, end, range) } else null
        val logs = externalOrNull { recentErrors(selector, start, end) }
        // 정적 앱은 로그만 조회하므로 로그가 실패하면 502입니다.
        if ((!hasBackend || points == null) && logs == null) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)

        val warnings =
            listOfNotNull(
                ErrorsWarningResponse(ErrorDataSource.COUNTS, COUNTS_FAILED).takeIf { hasBackend && points == null },
                ErrorsWarningResponse(ErrorDataSource.LOGS, LOGS_FAILED).takeIf { logs == null },
            )
        return ServiceErrorsResponse(
            env = env,
            range = range.param,
            total5xx = points?.sumOf { it.count },
            points = points.orEmpty(),
            recentErrors = logs.orEmpty(),
            warnings = warnings,
        )
    }

    private fun checkAccess(
        projectId: Long,
        env: AppEnv,
    ): AppType {
        val member = currentMemberService.requireActive()
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (member.role !in VIEWER_ROLES && app.owner.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if ((if (env == AppEnv.DEV) app.developImageName else app.deployImageName) == null) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("env", "배포가 없는 환경입니다.")))
        }
        return app.type
    }

    private fun errorCounts(
        selector: String,
        start: Instant,
        end: Instant,
        range: MetricsRange,
    ): List<ErrorCountPointResponse> {
        val filter = """$selector,status=~"5..",uri!~"/actuator.*""""
        val query = "sum(rate(http_server_requests_seconds_count{$filter}[${range.window.toMinutes()}m]))"
        val perSecond =
            prometheusClient
                .queryRange(query, start, end, range.step)
                .firstOrNull()
                ?.values
                .orEmpty()
        // 5xx 시계열이 없는 구간은 5xx가 없던 것이라 0건입니다.
        return generateSequence(start) { it.plus(range.step) }
            .takeWhile { !it.isAfter(end) }
            .map { at ->
                ErrorCountPointResponse(
                    OffsetDateTime.ofInstant(at, clock.zone),
                    ((perSecond[at] ?: 0.0) * range.step.seconds).roundToLong(),
                )
            }.toList()
    }

    private fun recentErrors(
        selector: String,
        start: Instant,
        end: Instant,
    ): List<ErrorLogResponse> =
        lokiClient.queryLogs("""{$selector,level="error",source=~"FE|BE"}""", start, end, RECENT_ERRORS_LIMIT).mapNotNull { line ->
            ErrorLogSource.entries.firstOrNull { it.name == line.labels[SOURCE_LABEL] }?.let { source ->
                ErrorLogResponse(OffsetDateTime.ofInstant(line.at, clock.zone), source, line.line)
            }
        }

    // 외부 조회 실패(502)만 null로 바꾸고, 그 밖의 예외는 그대로 던집니다.
    private fun <T> externalOrNull(block: () -> T): T? =
        try {
            block()
        } catch (e: BusinessException) {
            if (e.errorCode != ErrorCode.EXTERNAL_SYSTEM_FAILED) throw e
            null
        }

    private companion object {
        /** 요청 지표를 내보내는 백엔드가 있는 앱 타입 */
        val BACKEND_TYPES = setOf(AppType.FE_BE, AppType.FE_BE_DB)
        val VIEWER_ROLES = setOf(MemberRole.ADMIN, MemberRole.REVIEWER)

        const val RECENT_ERRORS_LIMIT = 50
        const val SOURCE_LABEL = "source"
        const val COUNTS_FAILED = "5xx 건수를 가져오지 못했습니다."
        const val LOGS_FAILED = "오류 로그를 가져오지 못했습니다."
    }
}
