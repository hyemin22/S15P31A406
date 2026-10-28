package kr.co.gscode.deployment.applog

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import java.time.Duration
import java.time.OffsetDateTime

/** 앱 로그의 중요도입니다. 로그 수집기(Fluent Bit, ADR 0030)의 `level` 라벨과 같습니다. */
enum class AppLogLevel { ERROR, WARN, INFO, DEBUG, TRACE }

/** 가져올 중요도입니다. 고른 중요도와 그보다 심각한 로그를 가져오고, [ALL]은 모두 가져옵니다. */
enum class AppLogLevelFilter { ERROR, WARN, INFO, ALL }

/** 조회 기간입니다. 운영 관리 오류 조회(OPS-04)와 같은 값이고, Loki가 7일 넘은 로그를 받지 않아 7일까지입니다(ADR 0030). */
enum class AppLogRange(
    val param: String,
    val duration: Duration,
) {
    HOUR("1h", Duration.ofHours(1)),
    DAY("24h", Duration.ofHours(24)),
    WEEK("7d", Duration.ofDays(7)),
    ;

    companion object {
        fun fromParam(value: String): AppLogRange? = entries.firstOrNull { it.param == value }
    }
}

/**
 * 운영 관리 앱 로그 내부 API(INT-06)의 응답입니다. 원문 그대로이며, 화면·AI 도구로 보내기 전에 [AppLogDigest]로 가리고 묶습니다.
 *
 * @property counts 기간 안의 중요도별 줄 수(모든 중요도)
 * @property lines 최신순 로그
 * @property truncated 기간 안의 로그가 가져온 줄 수보다 많을 수 있으면 true
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class OpsAppLogs(
    val imageName: String,
    val from: OffsetDateTime,
    val to: OffsetDateTime,
    val counts: Map<AppLogLevel, Long>,
    val lines: List<OpsAppLogLine>,
    val truncated: Boolean,
)

/** 로그 한 줄입니다. [source]는 `BE`·`FE`(가드레일 G-12)입니다. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class OpsAppLogLine(
    val at: OffsetDateTime,
    val level: AppLogLevel,
    val source: String,
    val logger: String?,
    val message: String,
    val stackTrace: String?,
)
