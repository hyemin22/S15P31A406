package kr.co.gscode.management.metrics.client

import java.time.Instant

/**
 * Prometheus 범위 질의 결과의 시계열 하나입니다.
 *
 * @property labels 시계열 라벨(예: `sum by (pod)`이면 `pod`)
 * @property values 시각별 값
 */
data class PrometheusSeries(
    val labels: Map<String, String>,
    val values: Map<Instant, Double>,
)
