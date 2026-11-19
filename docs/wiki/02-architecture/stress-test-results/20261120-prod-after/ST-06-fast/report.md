# ST-06 앱 스토어 첫 화면 몰림

- 대상: prod
- 시작: 2026-11-19T17:28:43Z · 부하 시간 1.0분 · 모델 `constant-arrival-rate`
- 생성: 2026-11-19T17:30:51.595Z (tools/load-test/report/build-report.mjs)

## 단계별 결과

| 단계 | 목표 | 실제 req/s | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 | 못 보낸 반복 | redis CPU(코어) | redis ms/req | redis 메모리 MiB | gw1-nginx CPU(코어) | gw1-nginx ms/req | gw1-nginx 메모리 MiB | auth3 CPU(코어) | auth3 ms/req | auth3 메모리 MiB | auth1 CPU(코어) | auth1 ms/req | auth1 메모리 MiB | portal-fe CPU(코어) | portal-fe ms/req | portal-fe 메모리 MiB | auth2 CPU(코어) | auth2 ms/req | auth2 메모리 MiB | gw3-nginx CPU(코어) | gw3-nginx ms/req | gw3-nginx 메모리 MiB | gw2-nginx CPU(코어) | gw2-nginx ms/req | gw2-nginx 메모리 MiB | deployment CPU(코어) | deployment ms/req | deployment 메모리 MiB | ops CPU(코어) | ops ms/req | ops 메모리 MiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 01-17open/s | 17 | 136.0 | 8160 | 36.9 | 56.1 | 108.0 | 288 | 0.00% | 200×8160 | 0 | 0.01 | 0.051 | 12 | 0.00 | 0.016 | 7 | 0.00 | 0.026 | 430 | 0.01 | 0.049 | 430 | 0.00 | 0.006 | 4 | 0.00 | 0.028 | 448 | 0.00 | 0.012 | 6 | 0.00 | 0.013 | 7 | 0.63 | 4.086 | 1084 | 0.01 | 0.059 | 481 |

- 시간 단위는 ms입니다. 「ms/req」는 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다(다른 일까지 포함한 상한값).
- 「못 보낸 반복」은 k6가 VU가 모자라 목표 도착률을 채우지 못한 횟수입니다(dropped_iterations).

## 요청 종류별

| 종류 | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| store-list | 1020 | 10.9 | 20.0 | 80.2 | 211 | 0.00% | 200×1020 |
| thumbnail | 7140 | 37.9 | 57.5 | 109.8 | 288 | 0.00% | 200×7140 |

## 확인(check)

| 확인 | 통과 | 실패 |
| --- | --- | --- |
| store-list 200 | 1020 | 0 |
| thumbnail 200 | 7140 | 0 |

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
