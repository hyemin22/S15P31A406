# ST-04 정적 앱 새 버전 공개 직후

- 대상: prod (`stress-static.dev.gscode.co.kr`)
- 시작: 2026-11-19T04:44:39Z · 부하 시간 1.0분 · 모델 `constant-arrival-rate`
- 생성: 2026-11-19T04:46:52.898Z (tools/load-test/report/build-report.mjs)

## 단계별 결과

| 단계 | 목표 | 실제 req/s | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 | 못 보낸 반복 | redis CPU(코어) | redis ms/req | redis 메모리 MiB | gw2-nginx CPU(코어) | gw2-nginx ms/req | gw2-nginx 메모리 MiB | auth CPU(코어) | auth ms/req | auth 메모리 MiB | gw1-nginx CPU(코어) | gw1-nginx ms/req | gw1-nginx 메모리 MiB | deployment CPU(코어) | deployment ms/req | deployment 메모리 MiB | portal-fe CPU(코어) | portal-fe ms/req | portal-fe 메모리 MiB | ops CPU(코어) | ops ms/req | ops 메모리 MiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 01-300users/60s | 5 | 55.0 | 3311 | 7.9 | 63.4 | 76.9 | 214 | 0.00% | 200×3311 | 0 | 0.02 | 0.260 | 9 | 0.03 | 0.330 | 11 | 0.08 | 0.959 | 406 | 0.03 | 0.349 | 7 | 0.00 | 0.042 | 1234 | 0.01 | 0.066 | 6 | 0.00 | 0.048 | 664 |

- 시간 단위는 ms입니다. 「ms/req」는 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다(다른 일까지 포함한 상한값).
- 「못 보낸 반복」은 k6가 VU가 모자라 목표 도착률을 채우지 못한 횟수입니다(dropped_iterations).

## 요청 종류별

| 종류 | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| shell-doc | 301 | 7.2 | 8.8 | 12.3 | 14 | 0.00% | 200×301 |
| shell-session | 301 | 5.7 | 7.4 | 12.4 | 27 | 0.00% | 200×301 |
| shell-asset | 602 | 8.2 | 12.4 | 16.2 | 22 | 0.00% | 200×602 |
| app-doc | 301 | 29.3 | 37.8 | 50.7 | 60 | 0.00% | 200×301 |
| app-asset | 1505 | 3.5 | 39.3 | 49.7 | 107 | 0.00% | 200×1505 |
| large-asset | 301 | 63.8 | 96.0 | 122.2 | 214 | 0.00% | 200×301 |

## 확인(check)

| 확인 | 통과 | 실패 |
| --- | --- | --- |
| shell-doc 200 | 301 | 0 |
| shell-session 200 | 301 | 0 |
| shell-asset 200 | 602 | 0 |
| app-doc 200 | 301 | 0 |
| app-asset 200 | 1505 | 0 |
| large-asset 200 | 301 | 0 |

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
