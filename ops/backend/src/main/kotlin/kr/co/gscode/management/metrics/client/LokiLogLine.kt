package kr.co.gscode.management.metrics.client

import java.time.Instant

/**
 * Loki 로그 질의 결과의 로그 한 줄입니다.
 *
 * @property labels 로그 스트림 라벨(예: `source`)
 * @property at 로그 시각
 * @property line 로그 내용
 */
data class LokiLogLine(
    val labels: Map<String, String>,
    val at: Instant,
    val line: String,
)
