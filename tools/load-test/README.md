# 서버 스트레스 테스트 도구 (k6)

[스트레스 테스트 계획](../../docs/wiki/02-architecture/stress-test-plan.md)의 시나리오 ST-00~09를 k6로 실행하고, 서버 지표와 함께 표·그래프 보고서를 만듭니다. 도구 선택은 [ADR 0058](../../docs/wiki/02-architecture/adr/0058-k6-load-testing.md)에 있습니다.

- k6는 설치하지 않고 Docker 이미지 `grafana/k6:1.3.0`으로 실행합니다(Docker Desktop 필요).
- 보고서 생성은 Node로 하고, 그래프는 Apache ECharts 5.6.0을 서버 렌더링해 정적 SVG로 만듭니다. 처음 한 번 `tools/load-test`에서 `npm ci`를 실행합니다(k6 실행에는 필요 없음).
- **운영 측정은 계획 8.6 「운영 측정 수칙」을 따르고, 실행 직전에 사람의 확인을 다시 받습니다.**

## 폴더

| 경로 | 내용 |
| --- | --- |
| `scenarios/st00-smoke.js` | ST-00 스모크: 각 요청 1회, 인증·경로·상태 코드 확인 |
| `scenarios/st01-auth-limit.js` | ST-01 auth 판정 한계(`OPTIONS /` → 405). ST-09는 같은 스크립트에 `HOLD_LAST_SEC` |
| `scenarios/st02-first-visit.js` | ST-02 앱 첫 방문 몰림(머리말 문서·세션·머리말 파일·iframe 문서·정적 파일) |
| `scenarios/st03-steady.js` | ST-03 평상시 사용(재방문 + 10초마다 주기 요청), VU 300 → 5,000 |
| `scenarios/st04-new-version.js` | ST-04 새 버전 공개 직후 300명 첫 방문 + 큰 파일 |
| `scenarios/st05-fullstack.js` | ST-05 fullstack 대시보드(DataLake·앱 DB 조회) |
| `scenarios/st06-app-store.js` | ST-06 앱 스토어 첫 화면(목록 + 썸네일) |
| `scenarios/st07-notifications.js` | ST-07 포털 알림 수 주기 조회 |
| `scenarios/st08-soak.js` | ST-08 지속(재방문 300 VU, 30분) |
| `lib/` | 공통 설정·단계 태그(`common.js`), 앱 방문(`visit.js`), 포털 API(`portal.js`) |
| `monitor/` | 서버 지표 수집: 로컬 프로세스(`sample-process.ps1`), 쿠버네티스 pod 상태·컨테이너 cgroup CPU·메모리(`sample-k8s.sh`), 운영 측정 감시(`watchdog.sh`). 모두 읽기 명령만 씀 |
| `report/` | 결과 → 표·CSV·SVG 그래프·`report.md`(`build-report.mjs`) |
| `run.sh` | 시나리오 실행 + 지표 수집 + 보고서 생성 |
| `results/` | 실행 결과(커밋하지 않음). 정리한 결과는 `docs/wiki/02-architecture/stress-test-results/`로 옮깁니다 |

## 준비

1. `cp tools/load-test/.env.loadtest.example tools/load-test/.env.loadtest`로 설정 파일을 만듭니다. 이 파일은 커밋하지 않습니다.
2. 테스트 계정으로 브라우저에서 테스트 앱을 연 뒤, 개발자 도구 → Application → Cookies에서 앱 주소의 `__Host-gscode_browser` 값을 `APP_COOKIE`에 넣습니다. 로그인 세션 8시간 동안 여러 VU가 같이 써도 됩니다(판정은 읽기만 함).
3. 포털 API 시나리오(ST-06·07)는 실행 직전에 받은 액세스 토큰을 `PORTAL_TOKEN`에 넣습니다. 5분이면 만료되므로 한 번 실행을 4분 이내로 둡니다.
4. 쿠키·토큰 값은 대화·커밋·보고서에 남기지 않습니다. `run.sh`는 값을 명령줄이 아니라 환경 변수로만 컨테이너에 넘깁니다.

로컬은 [로컬 통합 테스트](../../docs/wiki/03-conventions/local-e2e.md) 3-1절의 로컬 Kubernetes(Envoy·정적 게이트웨이)와 인증 서버가 떠 있어야 합니다. 앱 머리말까지 보려면 `deployment/frontend`에서 `npm run dev:app-shell`을 띄웁니다.

## 운영 측정

계획 8.2·8.6을 따릅니다. 2026-11-17 기준선은 아래 순서로 했습니다.

1. 설정 파일을 따로 둡니다: `LOADTEST_ENV=tools/load-test/.env.loadtest.prod` (`TARGET_NAME=prod`, `INSECURE_TLS` 비움, 앱 주소는 테스트 계정의 **확인용(dev) 주소**).
2. 부하 발생 서버: us-east-2에 m7g.xlarge를 만들고(태그 `Project=GSCode`, `Purpose=stress-test`, 종료 시 삭제 + 8시간 뒤 자동 종료) Docker와 `grafana/k6:1.3.0`을 받습니다. `REMOTE_HOST=ec2-user@<IP>`, `REMOTE_KEY=<키 파일>`을 주면 `run.sh`가 스크립트를 보내 그 서버에서 k6를 돌리고 결과를 가져옵니다. 값은 권한 600 env 파일로 넘기고 실행 뒤 지웁니다.
3. ALB 허용 대역: Argo CD Application `gscode-platform`의 Ingress 패치(`inbound-cidrs`)에 그 서버 IP를 측정 시간에만 더하고, 끝나면 백업한 값으로 되돌립니다(공유 인프라 변경, 사람 승인). SSM 파라미터는 바꾸지 않습니다.
4. 서버 지표: 운영 EKS에는 metrics-server가 없어 `SAMPLE_K8S_TARGETS`의 컨테이너에서 `/sys/fs/cgroup/cpu.stat`·`memory.current`를 `kubectl exec`로 5초마다 읽습니다(`cat`이 없는 Envoy·s3-signer는 빠짐).
5. 안전장치: 5xx·연결 실패·로그인 끊김(401·403·302)이 한 VU에서 5번 연달아 나오면 k6가 스스로 멈춥니다(`GUARD_CONSECUTIVE`, 0이면 끔). 원격 실행이면 `watchdog.sh`가 노드 수·플랫폼 pod 재시작 수를 10초마다 보고 늘면 원격 k6를 멈춥니다(`WATCHDOG=0`이면 끔).
6. 챌린지 5,000명 측정은 platform 노드 최대 5·RDS medium 등을 측정 시간에만 켜고 되돌립니다. 순서·멈춤 공지·비용은 [챌린지 측정 구성 켜고 끄기](../../docs/wiki/03-conventions/challenge-capacity-runbook.md)를 따릅니다.
7. 끝나면 ALB 허용 대역을 되돌리고 EC2·보안 그룹·키 페어를 지운 뒤, 남은 `Purpose=stress-test` 자원이 없는지 확인합니다.

주의:
- 앱 쿠키(`__Host-gscode_browser`)는 **앱 주소마다** 따로입니다. fullstack 앱은 `FULLSTACK_COOKIE`에 그 주소의 쿠키를 넣습니다.
- 측정 중 포털에서 다시 로그인하거나 탭 여러 개가 동시에 토큰을 재발급하면 로그인 세션이 끊겨 앱 쿠키도 무효가 됩니다. 그러면 auth가 요청마다 오류 화면(약 408KB, S15P31A406-597 이후 약 43KB)을 돌려줘 전송량이 크게 늘어납니다(2026-11-17 ST-08에서 30분에 26GB). 포털 토큰이 필요한 ST-06·07은 마지막에 돌립니다.

## 실행

```sh
bash tools/load-test/run.sh st00                         # 스모크
RUN_ID=20261117-local HOLD_SEC=60 bash tools/load-test/run.sh st01   # 단계 길이 바꾸기
RATES=300,400,500 bash tools/load-test/run.sh st01       # 단계 값 바꾸기
bash tools/load-test/run.sh st09                         # ST-01 마지막 단계를 120초 더 유지
RATE=17 DURATION_SEC=60 RESULT_SUFFIX=fast bash tools/load-test/run.sh st06
```

- 결과는 `tools/load-test/results/<RUN_ID>/<시나리오>[-<RESULT_SUFFIX>]/`에 생깁니다. `RUN_ID` 기본값은 `<날짜>-<TARGET_NAME>`입니다.
- 실행 중 멈추려면 Ctrl+C를 누릅니다. k6가 그때까지의 요약을 남기고 보고서도 만듭니다.
- 보고서만 다시 만들 때: `node tools/load-test/report/build-report.mjs <결과 폴더>`

### 시나리오별 주요 설정

| 변수 | 쓰는 곳 | 기본값 |
| --- | --- | --- |
| `RATES` | ST-01·09(초당 요청), ST-02(초당 방문) | 50,100,200,300,400,600,800 / 5,15,30,50 |
| `USERS` | ST-03(단계별 VU), ST-04·05·07·08 | 300,1000,2000,3000,5000 / 300 / 150 / 3000 / 300 |
| `HOLD_SEC`, `RAMP_SEC` | 단계 유지·증가 시간 | 시나리오마다 다름 |
| `HOLD_LAST_SEC` | ST-09 마지막 단계 추가 유지 | 120 |
| `DURATION_SEC` | ST-05·06·07·08 실행 시간 | 420 / 230 / 210 / 1800 |
| `RATE` | ST-06 초당 앱 스토어 열기 | 1.7 |
| `PRE_VUS`, `MAX_VUS` | 도착률 실행기의 VU 수 | 시나리오마다 다름 |

### ST-08과 포털 알림

포털 토큰이 5분이면 만료되므로 ST-08 스크립트는 앱 경로만 돌립니다. 같은 시간에 다른 터미널에서 ST-07을 4분씩 새 토큰으로 이어 붙여 돌립니다(`RESULT_SUFFIX=soak1`, `soak2`, ...).

## 결과 파일

| 파일 | 내용 |
| --- | --- |
| `report.md` | 단계별 표, 요청 종류별 표, check 결과, 그래프 |
| `stages.csv` | 단계별 실제 처리량, p50/p95/p99/max, 오류율, 상태 코드, 못 보낸 반복, 서버 CPU(코어)·요청당 CPU 시간·메모리 |
| `timeseries.csv` | 5초 단위 처리량·실패·백분위·VU·상태 코드 |
| `charts/*.svg` | 처리량, 응답 시간, 상태 코드, VU, 서버 CPU·메모리, 단계별 p95 |
| `report.json` | 위 내용을 모두 담은 구조화 자료(여러 실행을 묶은 보고서에 씀) |
| `summary.json`, `k6.log`, `meta.json` | k6 요약, 실행 로그, 단계 구간 |
| `server-process.csv`, `server-k8s.csv` | 서버 지표 원본 |
| `raw.csv.gz` | k6 요청 단위 원본(크기가 커서 커밋하지 않음) |

「요청당 CPU 시간(ms/req)」은 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다. 같은 프로세스의 다른 일(로그, GC, 주기 작업)까지 포함한 상한값입니다.

## 알려진 한계

- 모든 VU가 한 회원·한 쿠키를 씁니다. 회원·앱·날짜별 접속 기록 게이트가 첫 요청만 통과해, 접속 기록 큐는 실제보다 덜 쓰입니다(계획 8.2).
- 첫 방문은 HTML에 적힌 파일만 받습니다. 동적 import처럼 HTML에 없는 파일은 `EXTRA_PATHS`로 더합니다.
- 로컬은 k6·Envoy·auth가 한 PC의 CPU를 나눠 써서, 처리량 한계는 운영보다 낮게 나옵니다. 로컬 값은 요청당 CPU 시간 보정에만 씁니다.
- 로컬은 정적 게이트웨이에 서명 사이드카가 없습니다(SeaweedFS를 직접 읽음).
