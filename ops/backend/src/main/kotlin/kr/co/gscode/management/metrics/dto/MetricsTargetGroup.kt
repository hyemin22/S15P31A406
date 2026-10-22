package kr.co.gscode.management.metrics.dto

/**
 * Prometheus `http_sd_configs`가 읽는 수집 대상 묶음 하나입니다. 앱의 환경 하나마다 하나씩 둡니다.
 *
 * @property targets 수집할 호스트. 개발은 `{domain}.dev.{기본 도메인}`, 공개는 `{domain}.{기본 도메인}`입니다.
 * @property labels 지표에 붙일 라벨. `app_id`(앱 ID, OPS-03 조회에 씀), `app`(도메인), `env`(`DEV`·`PROD`)입니다.
 */
data class MetricsTargetGroup(
    val targets: List<String>,
    val labels: Map<String, String>,
)
