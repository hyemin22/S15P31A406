# 서버 스트레스 테스트 도구 (k6)

[스트레스 테스트 계획](../../docs/wiki/02-architecture/stress-test-plan.md)의 시나리오 ST-00~09를 k6로 실행하고, 서버 지표와 함께 표·그래프 보고서를 만듭니다. 도구 선택은 [ADR 0058](../../docs/wiki/02-architecture/adr/0058-k6-load-testing.md)에 있습니다.

- k6는 설치하지 않고 Docker 이미지 `grafana/k6:1.3.0`으로 실행합니다(Docker Desktop 필요).
- 보고서 생성은 Node로 하고, 그래프는 Apache ECharts 5.6.0을 서버 렌더링해 정적 SVG로 만듭니다. 처음 한 번 `tools/load-test`에서 `npm ci`를 실행합니다(k6 실행에는 필요 없음).
- `run.sh`는 본 측정 전에 **예상 전송량을 계산해 상한과 비교**하고, 같은 실행 경로로 **쿠키·토큰을 확인(사전 확인)**합니다. 둘 중 하나라도 통과하지 못하면 측정을 시작하지 않습니다.
- **운영 측정은 아래 「측정 전 점검표」와 계획 8.6 「운영 측정 수칙」을 따르고, 실행 직전에 사람의 확인을 다시 받습니다.**

## 폴더

| 경로 | 내용 |
| --- | --- |
| `scenarios/st00-smoke.js` | ST-00 스모크: 각 요청 1회, 인증·경로·상태 코드 확인 |
| `scenarios/precheck.js` | 사전 확인: 본 측정 직전 값 전달·쿠키 세션·포털 토큰 남은 시간 확인(`run.sh`가 자동 실행) |
| `scenarios/st01-auth-limit.js` | ST-01 auth 판정 한계(`OPTIONS /` → 405). ST-09는 같은 스크립트에 `HOLD_LAST_SEC` |
| `scenarios/st02-first-visit.js` | ST-02 앱 첫 방문 몰림(머리말 문서·세션·머리말 파일·iframe 문서·정적 파일) |
| `scenarios/st03-steady.js` | ST-03 평상시 사용(재방문 + 10초마다 주기 요청), VU 300 → 5,000 |
| `scenarios/st04-new-version.js` | ST-04 새 버전 공개 직후: 같은 순간에 첫 방문 + 큰 파일을 받는 동시 사용자 50 → 400명 |
| `scenarios/st05-fullstack.js` | ST-05 fullstack 대시보드(DataLake·앱 DB 조회) |
| `scenarios/st06-app-store.js` | ST-06 앱 스토어 첫 화면(목록 + 썸네일) |
| `scenarios/st07-notifications.js` | ST-07 포털 알림 수 주기 조회 |
| `scenarios/st08-soak.js` | ST-08 지속(재방문 300 VU, 30분) |
| `lib/` | 공통 설정·단계 태그(`common.js`), 시나리오 기본값(`defaults.js`), 앱 방문(`visit.js`), 포털 API(`portal.js`), 설정 파일 읽기(`load-env.sh`) |
| `monitor/` | 서버 지표 수집: 로컬 프로세스(`sample-process.ps1`), 쿠버네티스 pod 상태·컨테이너 cgroup CPU·메모리(`sample-k8s.sh`), 운영 측정 감시(`watchdog.sh`), 운영 관리 DB 전후 조회(`ops-db-snapshot.sh`·`.sql`). 모두 읽기 명령만 씀 |
| `report/` | 결과 → 표·CSV·SVG 그래프·`report.md`(`build-report.mjs`), 측정 묶음 페이지(`build-index.mjs`), 리허설 판정(`rehearsal-check.mjs`) |
| `estimate.mjs` | 시나리오별 예상 요청 수·전송량·부하 시간 계산, 상한 비교 |
| `run.sh` | 전송량 확인 → 사전 확인 → 시나리오 실행 + 지표 수집 → 보고서 생성 |
| `rehearse.sh` | 로컬 리허설: 모든 시나리오를 로컬 E2E에서 짧게 한 번씩 |
| `tests/` | 도구 테스트(`npm test`): 전송량 계산, `run.sh` 실행 전 단계, 가짜 HTTPS 서버에 실제 k6 |
| `.env.loadtest.example` | 설정 파일 예시(키 이름만) |
| `results/` | 실행 결과(커밋하지 않음). 정리한 결과는 `docs/wiki/02-architecture/stress-test-results/`로 옮깁니다 |

## 측정 전 점검표

2026-11-17·19 운영 측정의 [회고](../../docs/wiki/02-architecture/stress-test-retrospective.md)에서 나온 절차입니다. 운영 측정 전에 위에서부터 차례로 확인하고, 결과를 측정 기록(`notes.json`이나 세션 기록)에 남깁니다. 「도구」 칸은 도구가 대신 확인하는 부분입니다.

| # | 항목 | 언제 | 확인할 것 | 도구 |
| --- | --- | --- | --- | --- |
| 1 | **테스트 앱** | 전날 | 우리 팀이 소유하고 측정 계정이 접근할 수 있는 **확인용(dev) 앱**인지 포털 앱 상세의 담당자로 확인합니다(계획 8.1). 정적은 측정 전용 앱 stress-static, fullstack은 DataLake를 실제로 읽는 앱을 씁니다. 대상 API가 그 경로(Athena 등)를 실제로 타는지 ST-00과 Athena 쿼리 기록으로 미리 확인합니다. 남의 앱에 커밋·배포하지 않습니다 | — |
| 2 | **계정과 토큰** | 전날·당일 | 앱을 만들고 배포하는 계정과 측정 계정을 나눕니다(앱 계정 토큰은 시크릿 창에서 따로 받음). 측정 계정은 탭 하나만 쓰고 측정 중에는 다시 로그인하지 않습니다. 포털 토큰(5분)이 필요한 ST-06·07은 **맨 뒤에 묶어** 실행마다 새 토큰을 받습니다 | 사전 확인이 쿠키 세션과 토큰 남은 시간을 봄 |
| 3 | **접근 경로** | 전날 | 이 PC의 출구 IP가 EKS API·ALB·Grafana 허용 대역에 있는지, 22번(SSH)이 열려 있는지 확인합니다. 막히면 SSAFY EC2를 SSH 경유지(ProxyJump)로 씁니다. ALB 허용 대역 추가는 승인 문구에 **방법**(Argo CD 패치 또는 SSM + bootstrap)까지 적고 받습니다 | — |
| 4 | **도구** | 전날 | `rehearse.sh`로 모든 시나리오를 로컬에서 짧게 한 번씩 돌려 「통과」를 확인합니다(아래 「로컬 리허설」). 운영 측정 직전에는 ST-00으로 경로를 확인합니다 | `rehearse.sh`, 사전 확인 |
| 5 | **Windows 함정** | 당일 | Git Bash 경로 변환을 피합니다(`/gscode/...` 인자는 `MSYS2_ARG_CONV_EXCL`, `/dev/...`는 `MSYS_NO_PATHCONV=1`). Windows AWS CLI가 만든 키 파일의 CRLF를 지웁니다. 한글 본문은 파일로 넘기고(`--data-binary @file`), EC2 user-data는 영어로 씁니다 | — |
| 6 | **공지와 운영 상태** | 전날·전후 | 한계를 넘기는 시나리오(ST-01·03·09)는 팀·관리자에게 미리 알립니다. 측정 전후로 운영 관리 DB의 `app_health`·`notification`을 조회합니다(아래 「운영 관리 DB 전후 조회」) | `OPS_DB_PSQL`을 주면 `run.sh`가 전후 조회 |
| 7 | **예산** | 전날·다음 날 | `node tools/load-test/estimate.mjs`로 그날 돌릴 시나리오의 예상 전송량을 계산해 상한(50GB) 안으로 맞춥니다. 측정 다음 날 Bills CSV로 실제 요금을 확인합니다(`aws-cost-check`) | `run.sh`가 실행마다 계산, 운영은 상한을 넘으면 거절 |
| 8 | **정리** | 끝난 뒤 | 부하 서버·보안 그룹·키 페어·임시 IP·임시 pod(psql 포함)를 지우고, ALB 허용 대역을 되돌린 뒤 `Purpose=stress-test` 자원이 0개인지 확인합니다 | — |

## 준비

1. `cp tools/load-test/.env.loadtest.example tools/load-test/.env.loadtest`로 설정 파일을 만듭니다. 이 파일은 커밋하지 않습니다.
2. 테스트 계정으로 브라우저에서 테스트 앱을 연 뒤, 개발자 도구 → Application → Cookies에서 앱 주소의 `__Host-gscode_browser` 값을 `APP_COOKIE`에 넣습니다. 로그인 세션 8시간 동안 여러 VU가 같이 써도 됩니다(판정은 읽기만 함).
3. 포털 API 시나리오(ST-06·07)는 실행 직전에 받은 액세스 토큰을 `PORTAL_TOKEN`에 넣습니다. 5분이면 만료되므로 한 번 실행을 4분 이내로 둡니다.
4. 쿠키·토큰 값은 대화·커밋·보고서에 남기지 않습니다. `run.sh`는 값을 명령줄이 아니라 환경 변수로만 컨테이너에 넘깁니다.

로컬은 [로컬 통합 테스트](../../docs/wiki/03-conventions/local-e2e.md) 3-1절의 로컬 Kubernetes(Envoy·정적 게이트웨이)와 인증 서버가 떠 있어야 합니다. 앱 머리말까지 보려면 `deployment/frontend`에서 `npm run dev:app-shell`을 띄웁니다.

## 로컬 리허설

운영에서 처음 돌리는 시나리오가 없도록, 운영 측정 전날 로컬 E2E에서 모든 시나리오를 짧게 한 번씩 돌립니다. 2026-11-19에는 ST-04·06을 운영에서 처음 돌려 측정 중 도구 버그가 나왔습니다.

```sh
bash tools/load-test/rehearse.sh            # st00~st09 모두
bash tools/load-test/rehearse.sh st04 st06  # 고른 시나리오만
```

- 시나리오마다 `run.sh`를 그대로 부르므로 전송량 계산·사전 확인·k6·보고서까지 운영과 같은 경로를 탑니다. 단계 수는 2개 이상, 각 단계는 몇 초로 줄입니다(`rehearse.sh`의 `SHORT`). 전체 약 5분입니다.
- 로컬(`TARGET_NAME=local`, `REMOTE_HOST` 없음)에서만 돕니다. 운영 설정 파일로 실행하면 거절합니다.
- 값이 없는 시나리오는 건너뛰고 이유를 표에 남깁니다(예: 포털 토큰이 없으면 ST-06·07). 운영에서 돌릴 시나리오는 모두 「통과」여야 합니다.
- 「통과」는 k6가 정상 종료하고, 보고서에 요청이 있고, check 실패가 0건인 경우입니다. k6가 정상 종료했어도 요청을 하나도 보내지 못하면 실패입니다.
- 결과는 `results/<날짜>-rehearsal/`에 생깁니다.

## 사전 확인 (ST-00 사전 확인)

`run.sh`는 ST-00이 아닌 시나리오를 돌리기 직전에 `scenarios/precheck.js`를 **본 측정과 같은 경로**(로컬 Docker 또는 원격 부하 서버)·**같은 값**으로 돌립니다. 하나라도 실패하면 측정을 시작하지 않고 종료 코드 3으로 끝납니다.

| 시나리오 | 확인하는 것 |
| --- | --- |
| ST-01·02·03·08·09 | `APP_HOST`·`APP_COOKIE`가 k6까지 전달됐는지, 쿠키가 아직 로그인 세션인지(`/_gscode/auth/session` 200), `OPTIONS /` → 405 |
| ST-04 | 위 + `LARGE_PATH` 200 |
| ST-05 | `FULLSTACK_HOST`와 그 주소의 쿠키 세션. Athena를 읽는 API는 부르지 않음(앱 하루 한도) |
| ST-06·07 | `PORTAL_TOKEN`으로 알림 수 조회 200, 토큰 남은 시간 ≥ 예상 부하 시간 + 30초 |

- 결과는 결과 폴더의 `precheck.log`·`precheck.json`에 남습니다. 요청은 몇 건이라 측정에 영향이 없습니다.
- 2026-11-19 ST-04 첫 실행(쿠키가 k6에 전달되지 않아 요청 0건)과 2026-11-17 ST-08(끊긴 세션으로 30분 동안 오류 화면 26GB)을 시작 전에 막기 위한 것입니다.
- 끄려면 `PRECHECK=0`을 줍니다. 운영에서는 끄지 않습니다.

## 예상 전송량

`run.sh`는 실행마다 예상 부하 시간과 전송량을 출력하고, 같은 측정(`RUN_ID`) 폴더에서 이미 쓴 전송량(각 결과의 `summary.json` 실측)과 더해 상한과 비교합니다. 운영(`TARGET_NAME`이 `local`이 아님)에서 상한을 넘으면 종료 코드 4로 시작하지 않습니다. 상한은 계획 8.7의 50GB이고, 바꿀 근거가 있을 때만 `TRANSFER_CAP_GB`로 정합니다.

```sh
node tools/load-test/estimate.mjs                     # 모든 시나리오(지금 환경 변수 기준)
USERS=300,1000,2000,3000 node tools/load-test/estimate.mjs st03
node tools/load-test/estimate.mjs st02 --used tools/load-test/results/20261119-prod   # 이미 쓴 양 포함
```

기본값 그대로의 예상입니다(2026-11-19 기준 크기: 첫 방문 1.1MB, 큰 파일 4.2MB, 앱 스토어 화면 230KB).

| 시나리오 | 부하 시간(분) | 단위 수 | 요청 수 | 예상 전송량(GB) |
| --- | ---: | ---: | ---: | ---: |
| ST-00 | 1 | 1회 | 20 | 0.00 |
| ST-01 | 22 | 461,750건 | 461,750 | 0.46 |
| ST-02 | 13 | 18,775방문 | 187,750 | 20.8 |
| ST-03 | 28 | 60,900반복 | 1,004,850 | 49.0 |
| ST-04 | 4 | 2,250방문 | 24,750 | 11.9 |
| ST-05 | 7 | 6,300반복 | 12,600 | 0.06 |
| ST-06 | 3.8 | 391화면 | 3,128 | 0.09 |
| ST-07 | 4 | 22,500건 | 22,500 | 0.04 |
| ST-08 | 31 | 9,075반복 | 149,738 | 7.30 |
| ST-09 | 24 | 557,750건 | 557,750 | 0.56 |
| **합계** | 137 | | 2,424,836 | **90.2** |

- **기본값 전부를 하루에 돌리면 상한(50GB)을 넘습니다.** 한계에서 멈추는 시나리오(ST-01·03)는 실제로는 덜 쓰지만, 계산은 끝까지 돈다고 봅니다. 예: ST-03을 3,000 VU까지(`USERS=300,1000,2000,3000`)로 하면 27.3GB입니다.
- ST-02(20.8GB)는 2026-11-17 실측(20.7GB)과, ST-08(7.3GB)은 실측(6.9GB)과 맞습니다. 2026-11-17 하루 실측 합계는 66GB였습니다(무효 측정 26GB 포함).
- 크기는 운영 측정 `summary.json`의 실측값입니다. 테스트 앱이 바뀌면 ST-00 결과로 다시 재고 `EST_VISIT_KB`(첫 방문), `EST_LARGE_KB`(큰 파일), `EST_POLL_KB`(주기 요청 한 번), `EST_STORE_OPEN_KB`(앱 스토어 화면) 등으로 바꿉니다(`estimate.mjs` 맨 위).
- ST-03·08의 주기 요청은 작은 파일 2~3건을 조건부 요청 없이 매번 받습니다(한 번 약 130KB, 2026-11-17 실측). 그래서 두 시나리오 전송량의 대부분을 차지합니다. 기준선과 같은 요청 구성으로 비교하려고 그대로 둡니다.
- 세션이 끊기면 auth가 요청마다 오류 화면(약 408KB, S15P31A406-597 이후 약 43KB)을 돌려줘 예상보다 커집니다. 사전 확인과 안전장치(`GUARD_CONSECUTIVE`)가 이를 막습니다.

## 운영 관리 DB 전후 조회

ST-01·03·09처럼 auth가 흔들릴 수 있는 측정은 전후로 운영 관리의 앱 헬스(`app_health`)와 플랫폼 알림(`notification`)을 조회해 장애 판정·알림 발송이 있었는지 남깁니다. 조회는 `BEGIN READ ONLY` 안의 `SELECT`만 하고, 알림은 수신자·내용 없이 시각·제목·건수만 봅니다(`monitor/ops-db-snapshot.sql`).

- `OPS_DB_PSQL`(조회 명령)을 주면 `run.sh`가 측정 직전(`before`)과 직후(`after`)에 조회해 결과 폴더의 `ops-db-before.txt`·`ops-db-after.txt`로 남깁니다. 조회에 실패해도 측정은 계속합니다.
- 헬스체크는 30초마다 3회 연속 실패라 장애 판정이 90초 넘게 늦을 수 있습니다. ST-09는 몇 분 뒤 한 번 더 조회합니다.

```sh
# 따로 조회할 때: <이름> <결과 폴더> [측정 시작 시각(UTC)]
bash tools/load-test/monitor/ops-db-snapshot.sh after-5m tools/load-test/results/20261119-prod/ST-09 2026-11-19T04:49:00Z
```

운영 RDS는 VPC 밖에서 연결할 수 없으므로 [임시 psql 파드](../../infra/terraform/README.md#임시-psql-파드로-조회하기)로 조회합니다. 같은 파드 명령을 `-it` 대신 `-i`(표준 입력으로 SQL을 받음)로 바꾸고, `PGOPTIONS`로 읽기 전용 세션을 엽니다. Git Bash에서 `RDS_HOST`를 먼저 정한 뒤 설정합니다.

```sh
export OPS_DB_PSQL='kubectl --context gscode-eks -n gscode run lt-ops-db --rm -i --quiet --restart=Never --image=postgres:16-alpine --overrides='"'"'{
  "spec": {"nodeSelector": {"gscode.kr/zone": "platform"}, "containers": [{
    "name": "lt-ops-db", "image": "postgres:16-alpine", "stdin": true, "stdinOnce": true,
    "command": ["psql", "host='"$RDS_HOST"' dbname=gscode user=gscode_app sslmode=require", "-X", "-q", "-v", "ON_ERROR_STOP=1"],
    "env": [
      {"name": "PGPASSWORD", "valueFrom": {"secretKeyRef": {"name": "db-app", "key": "password"}}},
      {"name": "PGOPTIONS", "value": "-c default_transaction_read_only=on"}
    ]}]}}'"'"
```

- 임시 파드는 조회가 끝나면 지워집니다. 연결이 끊겨 남으면 `kubectl --context gscode-eks -n gscode delete pod lt-ops-db`로 지웁니다(점검표 8).
- 조회 결과는 파드 로그로 Loki에 갈 수 있어 개인정보 컬럼은 조회하지 않습니다.
- 로컬은 `OPS_DB_PSQL='docker exec -i gscode-local-postgres-1 psql -X -q -v ON_ERROR_STOP=1 -U gscode -d gscode'`처럼 씁니다. 설정 파일(`.env.loadtest`)에는 따옴표 없이 한 줄로 적습니다.

## 운영 측정

계획 8.2·8.6을 따릅니다. 2026-11-17 기준선은 아래 순서로 했습니다.

1. 설정 파일을 따로 둡니다: `LOADTEST_ENV=tools/load-test/.env.loadtest.prod` (`TARGET_NAME=prod`, `INSECURE_TLS` 비움, 앱 주소는 테스트 계정의 **확인용(dev) 주소**).
2. 부하 발생 서버: us-east-2에 m7g.xlarge를 만들고(태그 `Project=GSCode`, `Purpose=stress-test`, 종료 시 삭제 + 8시간 뒤 자동 종료) Docker와 `grafana/k6:1.3.0`을 받습니다. `REMOTE_HOST=ec2-user@<IP>`, `REMOTE_KEY=<키 파일>`을 주면 `run.sh`가 스크립트를 보내 그 서버에서 k6를 돌리고 결과를 가져옵니다. 값은 권한 600 env 파일로 넘기고 실행 뒤 지웁니다. 사전 확인도 같은 서버에서 돕니다.
3. ALB 허용 대역: Argo CD Application `gscode-platform`의 Ingress 패치(`inbound-cidrs`)에 그 서버 IP를 측정 시간에만 더하고, 끝나면 백업한 값으로 되돌립니다(공유 인프라 변경, 사람 승인). SSM 파라미터는 바꾸지 않습니다.
4. 서버 지표: 운영 EKS에는 metrics-server가 없어 `SAMPLE_K8S_TARGETS`의 컨테이너에서 `/sys/fs/cgroup/cpu.stat`·`memory.current`를 `kubectl exec`로 5초마다 읽습니다(`cat`이 없는 Envoy·s3-signer는 빠짐).
5. 안전장치: 5xx·연결 실패·로그인 끊김(401·403·302)이 한 VU에서 5번 연달아 나오면 k6가 스스로 멈춥니다(`GUARD_CONSECUTIVE`, 0이면 끔). 원격 실행이면 `watchdog.sh`가 노드 수·플랫폼 pod 재시작 수를 10초마다 보고 늘면 원격 k6를 멈춥니다(`WATCHDOG=0`이면 끔). 측정이 끝난 뒤에도 60초(`WATCHDOG_TAIL_SEC`, 생존 확인 20초 × 3회) 더 보고, 그때 늘면 멈추지 않고 `watchdog.log`에 「측정 끝 뒤 발견」과 늘어난 pod(`네임스페이스/pod 이전→지금`)를 남깁니다. 2026-11-20 ST-04는 끝나고 약 20초 뒤 Envoy Gateway 컨트롤러가 재시작해 끝나는 순간 한 번 본 감시가 놓쳤습니다(S15P31A406-612). 그래서 원격 측정 하나가 약 1분 길어집니다.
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
USERS=50,100,200 bash tools/load-test/run.sh st04        # 동시 사용자 단계 바꾸기
```

- 결과는 `tools/load-test/results/<RUN_ID>/<시나리오>[-<RESULT_SUFFIX>]/`에 생깁니다. `RUN_ID` 기본값은 `<날짜>-<TARGET_NAME>`입니다.
- 실행 중 멈추려면 Ctrl+C를 누릅니다. k6가 그때까지의 요약을 남기고 보고서도 만듭니다.
- 보고서만 다시 만들 때: `node tools/load-test/report/build-report.mjs <결과 폴더>`
- 종료 코드: 0 정상, 3 사전 확인 실패, 4 전송량 상한 초과, 그 밖은 k6 종료 코드(99 임계값, 108 안전장치 중단 등)

### 시나리오별 주요 설정

기본값은 `lib/defaults.js`에 있습니다. 전송량 계산(`estimate.mjs`)도 같은 값을 씁니다.

| 변수 | 쓰는 곳 | 기본값 |
| --- | --- | --- |
| `RATES` | ST-01·09(초당 요청), ST-02(초당 방문) | 50,100,200,300,400,600,800 / 5,15,30,50 |
| `USERS` | ST-03(단계별 VU), ST-04(단계별 동시 사용자), ST-05·07·08 | 300,1000,2000,3000,5000 / 50,100,200,400 / 150 / 3000 / 300 |
| `HOLD_SEC`, `RAMP_SEC` | 단계 유지·증가 시간 | 시나리오마다 다름 |
| `HOLD_LAST_SEC` | ST-09 마지막 단계 추가 유지 | 120 |
| `WAVES`, `WAVE_SEC` | ST-04 단계마다 한꺼번에 첫 방문하는 묶음 수와 간격 | 3, 20 |
| `DURATION_SEC` | ST-05·06·07·08 실행 시간 | 420 / 230 / 210 / 1800 |
| `RATE` | ST-06 초당 앱 스토어 열기 | 1.7 |
| `PRE_VUS`, `MAX_VUS` | 도착률 실행기의 VU 수 | 시나리오마다 다름 |
| `TRANSFER_CAP_GB` | 한 측정(`RUN_ID`)의 전송량 상한(운영만 막음) | 50 |
| `PRECHECK` | 0이면 사전 확인을 끔 | 1 |
| `OPS_DB_PSQL` | 운영 관리 DB 전후 조회 명령(없으면 조회 안 함) | — |

### ST-04 동시 접속 설계

ST-04는 새 버전 공개 직후 모든 사용자가 파일을 다시 받을 때 공용 정적 게이트웨이의 **서명 사이드카 메모리**를 봅니다(계획 5.3·7.5). 사이드카는 S3 응답을 메모리에 통째로 받으므로(S15P31A406-595 뒤 한도 512Mi, pod 3개) 위험을 가르는 값은 「분당 몇 명」이 아니라 **「같은 순간에 받는 큰 파일 수」**입니다.

- 2026-11-19 측정은 도착률(초당 5명, 1분)이었습니다. 같은 리전에서 방문 하나가 0.1초 안에 끝나 동시에 든 큰 파일이 1~2개뿐이었고, 메모리 위험은 재현되지 않았습니다(확인).
- 그래서 단계마다 `USERS`명이 같은 순간에 첫 방문(요청 10건, 1.1MB) + 큰 파일(`LARGE_PATH`, 4MB)을 받고, 이를 `WAVE_SEC`초 간격으로 `WAVES`번 되풀이합니다. 묶음 하나가 「새 버전 알림 뒤나 회의 시작에 같은 화면을 한꺼번에 여는 순간」입니다.
- 기본 단계 50 → 100 → 200 → 400명은 사이드카 메모리(진행 중 요청 × 파일 크기 × 최대 약 4배, 계획 7.5의 재산정)가 한도 512Mi에 닿는 **pod당 동시 약 32~128개**(세 pod에 고르게 나뉘면 전체 약 100~380개, 추정)의 앞뒤를 지나도록 잡았습니다. 목표 3,000명 중 인기 앱 하나에 몰리는 30%(900명, 계획 7.7)보다 작은 값입니다.
- 사이드카가 OOMKilled되면 502가 나고 안전장치·감시 스크립트가 멈춥니다. 그 단계를 한계로 기록합니다.
- **큰 파일 위치로 볼 것을 고릅니다.** S15P31A406-595 뒤 `/assets/` 파일은 nginx가 캐시하고, 처음 받는 파일도 pod마다 한 번만 사이드카로 보냅니다(`proxy_cache_lock`, 나머지는 최대 10초 기다림). 사이드카 메모리를 보려면 `LARGE_PATH`를 `/assets/` 밖의 파일(앱 `public/`의 큰 이미지처럼 캐시하지 않는 파일)로, 새 버전 직후 캐시 잠금 대기를 보려면 `/assets/` 파일로 둡니다. 사전 확인이 `LARGE_PATH`의 `X-Cache-Status`를 로그에 남깁니다.
  - S15P31A406-611 반영 뒤에는 `/assets/` 밖 파일도 nginx가 캐시합니다(HTML 문서와 50,000,000바이트 이상 파일 제외, [계획 7.5](../../docs/wiki/02-architecture/stress-test-plan.md#75-공용-정적-게이트웨이)). 그 뒤 `/loadtest/large-4mb.bin`으로 재면 첫 묶음 첫 요청만 사이드카로 가고 나머지는 캐시 잠금 대기와 캐시 응답을 봅니다. 사이드카 처리량을 따로 보려면 캐시하지 않는 크기(50,000,000바이트 이상)의 파일이 필요하지만 전송량이 크게 늘어 예산(8.7)을 먼저 계산합니다.
- `/assets/` 파일은 첫 묶음만 「새 버전 직후」(캐시 없음)이고 두 번째 묶음부터는 캐시에서 나갑니다. 다시 재려면 새로 배포합니다.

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
| `precheck.log`, `precheck.json` | 사전 확인 로그와 결과 |
| `ops-db-before.txt`, `ops-db-after.txt` | 운영 관리 DB 전후 조회(`OPS_DB_PSQL`을 줄 때) |
| `server-process.csv`, `server-k8s.csv` | 서버 지표 원본 |
| `raw.csv.gz` | k6 요청 단위 원본(크기가 커서 커밋하지 않음) |

「요청당 CPU 시간(ms/req)」은 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다. 같은 프로세스의 다른 일(로그, GC, 주기 작업)까지 포함한 상한값입니다.

## 도구 테스트

```sh
cd tools/load-test && npm ci && npm test
```

- 전송량 계산이 운영 실측과 맞는지, `run.sh`가 상한 초과·사전 확인 실패에서 k6를 돌리지 않는지, 리허설이 운영 설정을 거절하는지 봅니다(가짜 `docker`).
- Docker와 k6 이미지가 있으면 가짜 HTTPS 서버(`tests/mock-server.mjs`)에 실제 k6를 돌려 사전 확인, ST-04 동시 큰 파일 수, 리허설 전체를 확인합니다(약 6분). 운영·로컬 E2E 서버에는 요청하지 않습니다.
- 플랫폼 CI에는 포함하지 않습니다(ADR 0058).

## 알려진 한계

- 모든 VU가 한 회원·한 쿠키를 씁니다. 회원·앱·날짜별 접속 기록 게이트가 첫 요청만 통과해, 접속 기록 큐는 실제보다 덜 쓰입니다(계획 8.2).
- 첫 방문은 HTML에 적힌 파일만 받습니다. 동적 import처럼 HTML에 없는 파일은 `EXTRA_PATHS`로 더합니다.
- 로컬은 k6·Envoy·auth가 한 PC의 CPU를 나눠 써서, 처리량 한계는 운영보다 낮게 나옵니다. 로컬 값은 요청당 CPU 시간 보정에만 씁니다.
- 로컬은 정적 게이트웨이에 서명 사이드카가 없습니다(SeaweedFS를 직접 읽음). ST-04 리허설은 도구 확인용이고 사이드카 메모리는 운영에서만 봅니다.
- 사전 확인은 쿠키가 지금 유효한지만 봅니다. 측정 중에 세션이 끊기는 것은 안전장치가 잡습니다.
