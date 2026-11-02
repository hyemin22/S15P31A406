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
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.roundToLong

/**
 * 앱 환경의 오류(5xx 건수 추이와 최근 오류 로그)를 조회합니다(OPS-04, 기능 명세서 9.1.7).
 *
 * - 5xx 건수는 백엔드가 있는 앱만 Prometheus의 요청 지표(`http_server_requests_seconds_count`)에서 셉니다. 성능 지표(OPS-03)와 같은
 *   라벨(`app_id`, `env`)로 고르고, `/actuator` 요청(헬스체크·지표 수집)은 뺍니다.
 * - 점 하나의 건수는 카운터 값이 그 점 간격 동안 늘어난 만큼입니다. 시계열(상태 코드·주소·pod)마다 점 사이 증가분을 더하고,
 *   범위 안에서 새로 생긴 카운터는 그 값을, 값이 줄면(재시작) 새 값을 더합니다. `rate`로 세면 재시작 뒤 처음 난 5xx(카운터가 1로
 *   처음 생김)를 빼고, 점 간격보다 넓은 창이 겹쳐 한 건을 두 점에 나눠 세기 때문입니다.
 * - 최근 오류 로그는 Loki에서 최신 50건을 가져옵니다. EKS 로그 수집기(Fluent Bit, ADR 0030)가 붙인 라벨 `app_id`·`level`·`source`
 *   (`FE`·`BE`)로 고르고, 환경은 그 환경에 배포된 이미지의 digest(구조화 메타데이터 `image_digest`)로 거릅니다. 공개 승인은 개발 pod를
 *   그대로 공개로 올려서(ADR 0011) pod로는 환경을 알 수 없기 때문입니다. 두 환경이 같은 이미지면 같은 로그가 보이고, 새로 배포하면
 *   이전 이미지의 로그는 그 환경 조회에서 빠집니다(Loki에는 보관 기간 동안 남음). digest가 없는 이미지 이름이면 앱 전체 로그를 봅니다.
 * - 로그 기간은 조회한 순간까지입니다. 5xx 점처럼 끝 시각을 점 간격에 맞춰 내리면 마지막 점 뒤에 난 오류(24h에서 최대 5분)가 빠집니다.
 * - 수집기는 앱 로그 원문을 그대로 보내므로, logstash 형식 JSON 한 줄(가드레일 G-11)은 `message`와 예외 첫 줄(`stack_trace`)만
 *   보여 줍니다. JSON이 아니거나 `message`가 없는 줄은 원문 그대로입니다.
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
    private val jsonMapper: JsonMapper,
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
        val (type, imageName) = checkNotNull(transactionTemplate.execute { checkAccess(projectId, env) })

        // 성능 지표와 같은 시각에 점을 찍도록 끝 시각을 점 간격에 맞춥니다. 로그는 조회한 순간까지 봅니다.
        val now = clock.instant()
        val stepSeconds = range.step.seconds
        val end = Instant.ofEpochSecond(now.epochSecond / stepSeconds * stepSeconds)
        val start = end.minus(range.duration)
        val selector = """app_id="$projectId",env="${env.name}""""

        val hasBackend = type in BACKEND_TYPES
        val points = if (hasBackend) externalOrNull { errorCounts(selector, start, end, range) } else null
        val logs = externalOrNull { recentErrors(projectId, imageName, now.minus(range.duration), now) }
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
    ): Pair<AppType, String> {
        val member = currentMemberService.requireActive()
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (member.role !in VIEWER_ROLES && app.owner.id != member.id) throw BusinessException(ErrorCode.FORBIDDEN)
        val imageName =
            (if (env == AppEnv.DEV) app.developImageName else app.deployImageName)
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("env", "배포가 없는 환경입니다.")))
        return app.type to imageName
    }

    private fun errorCounts(
        selector: String,
        start: Instant,
        end: Instant,
        range: MetricsRange,
    ): List<ErrorCountPointResponse> {
        val filter = """$selector,status=~"5..",uri!~"/actuator.*""""
        // 점은 시작 시각 다음 점부터 찍고, 첫 점의 증가분을 셀 수 있게 시작 시각(한 점 앞)부터 카운터 값을 받습니다.
        // 시작 시각에도 점을 찍으면 그 앞 한 칸까지 세어 합계가 기간보다 한 칸 길어집니다.
        val baseline = start
        val counters = prometheusClient.queryRange("http_server_requests_seconds_count{$filter}", baseline, end, range.step)
        val counts = mutableMapOf<Instant, Double>()
        for (series in counters) {
            var previous: Double? = null
            for ((at, value) in series.values.toSortedMap()) {
                // 범위 안에서 새로 생긴 카운터는 그 값, 늘었으면 증가분, 줄었으면(재시작) 새 값
                val added =
                    when {
                        previous == null -> if (at.isAfter(baseline)) value else 0.0
                        value >= previous -> value - previous
                        else -> value
                    }
                if (at.isAfter(baseline)) counts.merge(at, added, Double::plus)
                previous = value
            }
        }
        // 5xx 시계열이 없는 구간은 5xx가 없던 것이라 0건입니다.
        return generateSequence(start.plus(range.step)) { it.plus(range.step) }
            .takeWhile { !it.isAfter(end) }
            .map { at -> ErrorCountPointResponse(OffsetDateTime.ofInstant(at, clock.zone), (counts[at] ?: 0.0).roundToLong()) }
            .toList()
    }

    private fun recentErrors(
        projectId: Long,
        imageName: String,
        start: Instant,
        end: Instant,
    ): List<ErrorLogResponse> {
        val imageFilter = IMAGE_DIGEST.find(imageName)?.let { """ | image_digest="${it.groupValues[1]}"""" }.orEmpty()
        val query = """{app_id="$projectId",level="error",source=~"FE|BE"}$imageFilter"""
        return lokiClient.queryLogs(query, start, end, RECENT_ERRORS_LIMIT).mapNotNull { line ->
            ErrorLogSource.entries.firstOrNull { it.name == line.labels[SOURCE_LABEL] }?.let { source ->
                ErrorLogResponse(OffsetDateTime.ofInstant(line.at, clock.zone), source, messageOf(line.line))
            }
        }
    }

    // logstash 형식 JSON 줄이면 "메시지 — 예외 첫 줄"을, 그 밖의 줄은 원문을 돌려줍니다.
    private fun messageOf(line: String): String {
        if (!line.startsWith("{")) return line
        val json =
            try {
                jsonMapper.readTree(line)
            } catch (e: JacksonException) {
                return line
            }
        val message = json.path("message").takeIf { it.isString }?.stringValue() ?: return line
        val exception =
            json
                .path("stack_trace")
                .takeIf { it.isString }
                ?.stringValue()
                ?.lineSequence()
                ?.first()
                ?.trim()
        return if (exception.isNullOrEmpty()) message else "$message — $exception"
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

        /** digest로 고정한 이미지 참조(`<저장소>@sha256:<64자>`)의 digest */
        val IMAGE_DIGEST = Regex("@(sha256:[0-9a-f]{64})$")

        const val RECENT_ERRORS_LIMIT = 50
        const val SOURCE_LABEL = "source"
        const val COUNTS_FAILED = "5xx 건수를 가져오지 못했습니다."
        const val LOGS_FAILED = "오류 로그를 가져오지 못했습니다."
    }
}
