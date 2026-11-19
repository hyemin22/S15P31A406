# 스트레스 테스트 측정 결과

[스트레스 테스트 계획](../stress-test-plan.md)의 시나리오를 실제로 돌린 결과입니다. 측정 한 번이 폴더 하나이고, 개선 전후를 같은 시나리오로 비교합니다. 도구 사용법은 [`tools/load-test/`](../../../../tools/load-test/README.md)에 있습니다.

| 측정 | 날짜 | 환경 | 시나리오 | 요약 |
| --- | --- | --- | --- | --- |
| [20261117-local](20261117-local/index.md) | 2026-11-17 | 로컬 E2E(노트북) | ST-00, ST-01, ST-01-anon | 스크립트 확인. auth 판정 1건 CPU 약 3ms(추정 위쪽 끝), 로그인 전 401 화면 408KB·18~25ms/건 발견 |
| [20261117-prod-baseline](20261117-prod-baseline/index.md) | 2026-11-17 | 운영 EKS(지금 구성), 부하는 us-east-2 임시 EC2 | ST-00, 01, 02, 03, 05, 07, 08 | 정적 게이트웨이 서명 사이드카가 동시 사용자 약 1,500~2,000명에서 먼저 막힘(3,000명에서 OOM). auth는 초당 약 900건에서 포화 → 재시작 |
| [20261119-prod-remaining](20261119-prod-remaining/index.md) | 2026-11-19 | 운영 EKS(같은 구성), 부하는 us-east-2 임시 EC2 | ST-04, 05, 06, 09 | Athena 캐시 만료 순간 같은 쿼리 20번 동시 실행. auth 전면 503 약 55초로는 장애 판정·알림 0건. 정적 앱 300명 1분 첫 방문·앱 스토어는 오류 0 |
| [20261120-prod-after](20261120-prod-after/index.md) | 2026-11-20 | 운영 EKS(개선 후: auth pod 3개, 정적 게이트웨이 pod 3개·nginx 캐시, 상태 확인 분리), 부하는 us-east-2 임시 EC2 | ST-00, 01, 01-anon, 02, 03, 04, 06, 09 | 목표 3,000명 합격(ST-03 p95 18.9ms, ST-02 p95 28ms). auth 한계 초당 약 2,000건(2배), 넘어도 재시작 없음. 캐시 안 하는 큰 파일 동시 400명은 p95 25초 |

## 폴더 구성

| 파일 | 내용 |
| --- | --- |
| `index.md` | 측정 요약, 발견 사항, 예측과 실측, 시나리오별 그래프 |
| `index.html` | 같은 내용을 한 페이지로 본 보고서(외부 자원 없음, 브라우저로 열기) |
| `notes.json` | 사람이 적은 해석·발견 사항(`index.*`를 만들 때 읽음) |
| `<시나리오>/report.md` | 단계별 표, 요청 종류별 표, check 결과, 그래프 |
| `<시나리오>/stages.csv`, `timeseries.csv` | 단계별·5초 단위 수치 |
| `<시나리오>/charts/*.svg` | 처리량, 응답 시간, 상태 코드, VU, 서버 CPU·메모리 |
| `<시나리오>/report.json`, `summary.json`, `meta.json`, `k6.log`, `server-*.csv` | 원자료(요청 단위 원본 `raw.csv.gz`는 크기 때문에 커밋하지 않음) |

## 결과를 더하는 방법

1. `tools/load-test/run.sh`로 시나리오를 돌립니다. 결과는 `tools/load-test/results/<RUN_ID>/`에 생깁니다.
2. 그 폴더에 `notes.json`(형식은 `tools/load-test/report/build-index.mjs` 머리말)으로 해석을 적고 `node tools/load-test/report/build-index.mjs tools/load-test/results/<RUN_ID>`를 실행합니다.
3. `raw.csv.gz`를 빼고 이 폴더로 옮긴 뒤 위 표에 한 줄을 더하고, [계획 9절](../stress-test-plan.md#9-측정-결과)을 채웁니다.

```sh
R=20261117-local
(cd tools/load-test/results/$R && tar --exclude=raw.csv.gz -cf - .) | (mkdir -p docs/wiki/02-architecture/stress-test-results/$R && cd docs/wiki/02-architecture/stress-test-results/$R && tar -xf -)
```

쿠키·토큰 값이 결과에 들어가지 않았는지 옮기기 전에 확인합니다(스크립트는 값을 요청 태그·로그에 남기지 않습니다).
