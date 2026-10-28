package kr.co.gscode.management.metrics.dto

import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.domain.AppLogLevel
import kr.co.gscode.management.metrics.domain.AppLogLevelFilter
import kr.co.gscode.management.metrics.domain.ErrorLogSource
import java.time.OffsetDateTime

/**
 * 앱 로그(INT-06). 배포 플랫폼이 담당 현업자·관리자에게 보여 주기 전에 비밀값을 가리고 같은 오류를 묶으므로, 여기서는 원문을 나눠 담기만 합니다.
 *
 * @property imageName 로그를 고른 그 환경의 이미지. digest가 있으면 그 이미지의 로그만 담습니다.
 * @property counts 기간 안의 중요도별 줄 수. [level]과 관계없이 모든 중요도를 셉니다.
 * @property lines 최신순 로그. 최대 limit줄
 * @property truncated 기간 안의 로그가 limit줄보다 많아 오래된 줄을 뺐을 수 있으면 true
 */
data class AppLogsResponse(
    val env: AppEnv,
    val range: String,
    val level: AppLogLevelFilter,
    val imageName: String,
    val from: OffsetDateTime,
    val to: OffsetDateTime,
    val counts: Map<AppLogLevel, Long>,
    val lines: List<AppLogLineResponse>,
    val truncated: Boolean,
)

/**
 * 로그 한 줄입니다.
 *
 * @property logger logstash 형식 JSON 줄의 `logger_name`. 그 밖의 줄은 null
 * @property message JSON 줄이면 `message`, 그 밖의 줄은 첫 줄. 최대 2,000자
 * @property stackTrace JSON 줄이면 `stack_trace`, 그 밖의 줄은 둘째 줄부터(수집기가 묶은 예외 스택). 없으면 null, 최대 8,000자
 */
data class AppLogLineResponse(
    val at: OffsetDateTime,
    val level: AppLogLevel,
    val source: ErrorLogSource,
    val logger: String?,
    val message: String,
    val stackTrace: String?,
)
