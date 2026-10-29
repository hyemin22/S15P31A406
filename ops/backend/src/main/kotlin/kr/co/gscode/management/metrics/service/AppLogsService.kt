package kr.co.gscode.management.metrics.service

import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.client.LokiClient
import kr.co.gscode.management.metrics.client.LokiLogLine
import kr.co.gscode.management.metrics.domain.AppLogLevel
import kr.co.gscode.management.metrics.domain.AppLogLevelFilter
import kr.co.gscode.management.metrics.domain.ErrorLogSource
import kr.co.gscode.management.metrics.domain.MetricsRange
import kr.co.gscode.management.metrics.dto.AppLogLineResponse
import kr.co.gscode.management.metrics.dto.AppLogsResponse
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 부르는 앱 로그 조회(INT-06, [ADR 0036](docs/wiki/02-architecture/adr/0036-app-logs-via-ops-internal-api.md))입니다.
 * 앱 제작자와 AI 도구가 오류를 고치도록 배포 플랫폼(LOG-01, MCP `get_app_logs`)이 이 결과를 넘겨 줍니다.
 *
 * - 누가 볼 수 있는지는 배포 플랫폼이 확인합니다. 이 API는 배포 플랫폼 내부 호출 JWT로만 열립니다.
 * - 로그는 오류 조회(OPS-04)와 같이 `app_id`·`source`(`FE`·`BE`) 라벨과 그 환경 이미지의 digest(`image_digest`)로 고릅니다.
 *   확인용 배포는 빌드가 성공하면 이미지를 먼저 기록하므로, 새 이미지가 뜨지 못하고 다시 시작을 되풀이해도(CrashLoop) 그 로그가 잡힙니다.
 * - 중요도별 건수는 [AppLogLevelFilter]와 관계없이 기간 안의 모든 줄을 셉니다.
 * - 원문을 그대로 나눠 담습니다. 비밀값 가리기와 같은 오류 묶기는 화면·AI 도구로 보내는 배포 플랫폼이 합니다.
 * - Loki 주소가 없으면(로컬) 로그가 없다고 답하지 않고 503(ERR-LOG-03)입니다. 오류가 없다고 잘못 알리지 않기 위해서입니다.
 */
@Service
class AppLogsService(
    private val appRepository: AppRepository,
    private val lokiClient: LokiClient,
    private val transactionTemplate: TransactionTemplate,
    private val clock: Clock,
    private val jsonMapper: JsonMapper,
) {
    /**
     * 앱 환경의 로그와 중요도별 건수를 조회한다.
     *
     * @param limit 가져올 최대 줄 수(1~[MAX_LIMIT])
     * @throws BusinessException 앱이 없을 때 (404, ERR-PROJ-01), 배포가 없는 환경일 때 (400, ERR-COMMON-01),
     *   Loki 주소가 없을 때 (503, ERR-LOG-03), Loki 조회가 실패했을 때 (502, ERR-COMMON-07)
     */
    fun logs(
        projectId: Long,
        env: AppEnv,
        range: MetricsRange,
        level: AppLogLevelFilter,
        limit: Int,
    ): AppLogsResponse {
        val imageName = checkNotNull(transactionTemplate.execute { imageName(projectId, env) })
        if (!lokiClient.isConfigured) throw BusinessException(ErrorCode.LOG_STORE_NOT_CONFIGURED)

        val end = clock.instant()
        val start = end.minus(range.duration)
        val imageFilter = IMAGE_DIGEST.find(imageName)?.let { """ | image_digest="${it.groupValues[1]}"""" }.orEmpty()
        val selector = """app_id="$projectId",source=~"FE|BE""""
        val levelMatcher = level.levels?.joinToString("|", """,level=~"""", "\"") { it.label }.orEmpty()

        val counted =
            lokiClient.countBy(
                "sum by (level) (count_over_time({$selector}$imageFilter [${range.duration.toMinutes()}m]))",
                LEVEL_LABEL,
                end,
            )
        val lines = lokiClient.queryLogs("{$selector$levelMatcher}$imageFilter", start, end, limit)
        return AppLogsResponse(
            env = env,
            range = range.param,
            level = level,
            imageName = imageName,
            from = OffsetDateTime.ofInstant(start, clock.zone),
            to = OffsetDateTime.ofInstant(end, clock.zone),
            counts = AppLogLevel.entries.associateWith { counted[it.label] ?: 0 },
            lines = lines.mapNotNull(::toLine),
            truncated = lines.size >= limit,
        )
    }

    private fun imageName(
        projectId: Long,
        env: AppEnv,
    ): String {
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        return (if (env == AppEnv.DEV) app.developImageName else app.deployImageName)
            ?: throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError("env", "배포가 없는 환경입니다.")))
    }

    private fun toLine(line: LokiLogLine): AppLogLineResponse? {
        val source = ErrorLogSource.entries.firstOrNull { it.name == line.labels[SOURCE_LABEL] } ?: return null
        val level = AppLogLevel.fromLabel(line.labels[LEVEL_LABEL]) ?: AppLogLevel.INFO
        val at = OffsetDateTime.ofInstant(line.at, clock.zone)
        val json = jsonOf(line.line)
        val message = json?.path("message")?.takeIf { it.isString }?.stringValue()
        if (json == null || message == null) {
            // 수집기가 Spring Boot 기본 형식의 예외 스택을 앞 줄과 묶어 보내므로 둘째 줄부터를 스택으로 봅니다.
            val first = line.line.substringBefore('\n')
            val rest = line.line.substringAfter('\n', "").takeIf { it.isNotBlank() }
            return AppLogLineResponse(at, level, source, null, first.take(MAX_MESSAGE), rest?.take(MAX_STACK_TRACE))
        }
        return AppLogLineResponse(
            at = at,
            level = level,
            source = source,
            logger = json.path("logger_name").takeIf { it.isString }?.stringValue(),
            message = message.take(MAX_MESSAGE),
            stackTrace =
                json
                    .path("stack_trace")
                    .takeIf { it.isString }
                    ?.stringValue()
                    ?.takeIf { it.isNotBlank() }
                    ?.take(MAX_STACK_TRACE),
        )
    }

    // logstash 형식 JSON 줄(가드레일 G-11)이면 읽고, 아니면 null입니다.
    private fun jsonOf(line: String): JsonNode? {
        if (!line.startsWith("{")) return null
        return try {
            jsonMapper.readTree(line)
        } catch (e: JacksonException) {
            null
        }
    }

    companion object {
        const val MAX_LIMIT = 200
        private const val MAX_MESSAGE = 2_000
        private const val MAX_STACK_TRACE = 8_000
        private const val SOURCE_LABEL = "source"
        private const val LEVEL_LABEL = "level"

        /** digest로 고정한 이미지 참조(`<저장소>@sha256:<64자>`)의 digest */
        private val IMAGE_DIGEST = Regex("@(sha256:[0-9a-f]{64})$")
    }
}
