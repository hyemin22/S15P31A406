package kr.co.gscode.management.metrics.client

/**
 * Prometheus 현재 값 질의 결과의 표본 하나입니다.
 *
 * @property labels 표본 라벨(예: `max by (app_id, env)`이면 `app_id`·`env`)
 * @property value 지금 시각의 값
 */
data class PrometheusSample(
    val labels: Map<String, String>,
    val value: Double,
)
