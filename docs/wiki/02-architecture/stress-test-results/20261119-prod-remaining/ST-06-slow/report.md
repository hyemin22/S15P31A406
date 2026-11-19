# ST-06 앱 스토어 첫 화면 몰림

- 대상: prod
- 시작: 2026-11-19T04:59:18Z · 부하 시간 3.8분 · 모델 `constant-arrival-rate`
- 생성: 2026-11-19T05:32:04.382Z (tools/load-test/report/build-report.mjs)

## 단계별 결과

| 단계 | 목표 | 실제 req/s | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 | 못 보낸 반복 | redis CPU(코어) | redis ms/req | redis 메모리 MiB | auth CPU(코어) | auth ms/req | auth 메모리 MiB | gw1-nginx CPU(코어) | gw1-nginx ms/req | gw1-nginx 메모리 MiB | deployment CPU(코어) | deployment ms/req | deployment 메모리 MiB | portal-fe CPU(코어) | portal-fe ms/req | portal-fe 메모리 MiB | gw2-nginx CPU(코어) | gw2-nginx ms/req | gw2-nginx 메모리 MiB | ops CPU(코어) | ops ms/req | ops 메모리 MiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 01-1.7open/s | 1.7 | 13.6 | 3136 | 38.6 | 55.3 | 91.3 | 273 | 0.00% | 200×3136 | 0 | 0.01 | 0.538 | 11 | 0.01 | 0.558 | 686 | 0.00 | 0.101 | 6 | 0.09 | 6.024 | 1236 | 0.00 | 0.047 | 6 | 0.00 | 0.101 | 10 | 0.00 | 0.218 | 661 |

- 시간 단위는 ms입니다. 「ms/req」는 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다(다른 일까지 포함한 상한값).
- 「못 보낸 반복」은 k6가 VU가 모자라 목표 도착률을 채우지 못한 횟수입니다(dropped_iterations).

## 요청 종류별

| 종류 | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| store-list | 392 | 12.7 | 19.1 | 49.6 | 93 | 0.00% | 200×392 |
| thumbnail | 2744 | 39.7 | 56.4 | 93.8 | 273 | 0.00% | 200×2744 |

## 확인(check)

| 확인 | 통과 | 실패 |
| --- | --- | --- |
| store-list 200 | 392 | 0 |
| thumbnail 200 | 2744 | 0 |

## 그래프

세로 띠는 단계 구간입니다.

### 처리량과 실패 요청

![처리량과 실패 요청](charts/throughput.svg)

### 응답 시간 백분위

![응답 시간 백분위](charts/latency.svg)

### 상태 코드

![상태 코드](charts/status.svg)

### 활성 가상 사용자

![활성 가상 사용자](charts/vus.svg)

### 서버 프로세스 CPU

![서버 프로세스 CPU](charts/server-cpu.svg)

### 서버 프로세스 메모리(Working Set)

![서버 프로세스 메모리(Working Set)](charts/server-mem.svg)

## 파일

- `stages.csv`, `timeseries.csv`(5초 단위), `report.json`: 이 표와 그래프의 원자료
- `summary.json`, `k6.log`: k6 요약과 실행 로그
- `raw.csv.gz`: k6 요청 단위 원본(커밋하지 않음)
