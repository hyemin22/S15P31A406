# ST-05 인기 fullstack 대시보드

- 대상: prod (`refining-news.dev.gscode.co.kr`)
- 시작: 2026-11-17T05:30:02Z · 부하 시간 7.0분 · 모델 `constant-vus`
- 생성: 2026-11-17T05:38:10.893Z (tools/load-test/report/build-report.mjs)

## 단계별 결과

| 단계 | 목표 | 실제 req/s | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 | 못 보낸 반복 | redis CPU(코어) | redis ms/req | redis 메모리 MiB | portal-fe CPU(코어) | portal-fe ms/req | portal-fe 메모리 MiB | gw2-nginx CPU(코어) | gw2-nginx ms/req | gw2-nginx 메모리 MiB | gw1-nginx CPU(코어) | gw1-nginx ms/req | gw1-nginx 메모리 MiB | ops CPU(코어) | ops ms/req | ops 메모리 MiB | deployment CPU(코어) | deployment ms/req | deployment 메모리 MiB | auth CPU(코어) | auth ms/req | auth 메모리 MiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 01-150vu | 150 | 30.0 | 12588 | 6.7 | 9.2 | 15.3 | 85 | 0.00% | 200×12588 | 0 | 0.02 | 0.535 | 7 | 0.00 | 0.036 | 6 | 0.00 | 0.078 | 11 | 0.00 | 0.078 | 6 | 0.00 | 0.145 | 654 | 0.00 | 0.127 | 1241 | 0.05 | 1.703 | 394 |

- 시간 단위는 ms입니다. 「ms/req」는 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다(다른 일까지 포함한 상한값).
- 「못 보낸 반복」은 k6가 VU가 모자라 목표 도착률을 채우지 못한 횟수입니다(dropped_iterations).

## 요청 종류별

| 종류 | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| datalake | 6294 | 6.5 | 8.9 | 15.6 | 69 | 0.00% | 200×6294 |
| app-db | 6294 | 6.8 | 9.5 | 15.1 | 85 | 0.00% | 200×6294 |

## 확인(check)

| 확인 | 통과 | 실패 |
| --- | --- | --- |
| datalake 200 | 6294 | 0 |
| app-db 200 | 6294 | 0 |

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
