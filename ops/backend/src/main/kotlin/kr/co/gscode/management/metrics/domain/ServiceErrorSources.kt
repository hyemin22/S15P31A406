package kr.co.gscode.management.metrics.domain

/** 오류 로그의 출처입니다(OPS-04). 앱 로그의 `source` 라벨 값과 같습니다. */
enum class ErrorLogSource { FE, BE }

/** 오류 조회(OPS-04)에서 실패한 쪽입니다. 5xx 건수는 Prometheus, 오류 로그는 Loki에서 가져옵니다. */
enum class ErrorDataSource { COUNTS, LOGS }
