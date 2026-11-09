package kr.co.gscode.management.metrics.dto

import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.metrics.domain.ErrorDataSource
import kr.co.gscode.management.metrics.domain.ErrorLogSource
import java.time.OffsetDateTime

/**
 * 오류(OPS-04).
 *
 * @property range 조회 범위(`1h`·`24h`·`7d`)
 * @property total5xx 기간 안의 5xx 건수. 백엔드가 없는 앱이거나 건수 조회가 실패하면 null
 * @property total5xxByStatus 기간 안의 상태 코드별 5xx 건수(상태 코드 순, 0건인 코드는 빠짐). [total5xx]가 null이면 null
 * @property points 점 간격마다의 5xx 건수. 오래된 순이고, 백엔드가 없는 앱이거나 건수 조회가 실패하면 빈 목록
 * @property totalErrorLogs 기간 안의 오류 로그(ERROR) 건수. 건수 조회가 실패하면 null
 * @property errorLogPoints 점 간격마다의 오류 로그 건수. [points]와 같은 시각이고, 건수 조회가 실패하면 빈 목록
 * @property recentErrors 최근 오류 로그. 조회한 순간까지의 최신순 최대 50건이고, 로그 조회가 실패하면 빈 목록
 * @property warnings 5xx 건수·오류 로그 건수·오류 로그 중 일부만 실패했을 때 실패한 쪽과 안내
 */
data class ServiceErrorsResponse(
    val env: AppEnv,
    val range: String,
    val total5xx: Long?,
    val total5xxByStatus: Map<String, Long>?,
    val points: List<ErrorCountPointResponse>,
    val totalErrorLogs: Long?,
    val errorLogPoints: List<ErrorLogCountPointResponse>,
    val recentErrors: List<ErrorLogResponse>,
    val warnings: List<ErrorsWarningResponse>,
)

/**
 * 한 점 간격 동안의 5xx 건수입니다.
 *
 * @property count 그 간격의 5xx 건수([byStatus]의 합)
 * @property byStatus 상태 코드별 건수(상태 코드 순, 0건인 코드는 빠짐)
 */
data class ErrorCountPointResponse(
    val at: OffsetDateTime,
    val count: Long,
    val byStatus: Map<String, Long>,
)

/** 한 점 간격 동안 앱이 남긴 오류 로그(ERROR) 건수입니다. */
data class ErrorLogCountPointResponse(
    val at: OffsetDateTime,
    val count: Long,
)

/**
 * 오류 로그 한 줄입니다.
 *
 * @property message logstash 형식 JSON 줄이면 `message`(예외가 있으면 " — 예외 첫 줄"을 붙임), 그 밖의 줄은 원문
 */
data class ErrorLogResponse(
    val at: OffsetDateTime,
    val source: ErrorLogSource,
    val message: String,
)

/** 실패한 쪽과 안내입니다. */
data class ErrorsWarningResponse(
    val source: ErrorDataSource,
    val message: String,
)
