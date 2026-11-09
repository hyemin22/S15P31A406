# 0029. 앱 썸네일 자동 촬영은 배포 플랫폼이 발급한 단기 촬영 토큰과 Jenkins의 Playwright 일회용 컨테이너로 한다

- 상태: 제안
- 날짜: 2026-10-27
- 결정자: 정예준 (yejun614)
- 관련: 앱 썸네일(S15P31A406-261, 요구사항에 없던 기능으로 사용자가 요청), [ADR 0013](0013-ci-disposable-build-containers.md), [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0016](0016-app-host-authentication-envoy.md), [ADR 0021](0021-app-monitoring-service-tokens.md), [ADR 0024](0024-app-shell-iframe.md)

## 배경

- 앱 스토어 카드와 앱 상세에 앱 화면 썸네일을 보여 줍니다. 현업자·관리자가 직접 올리는 것(PROJ-13) 말고도, 확인용(개발) 배포가 끝나면 첫 화면을 자동으로 찍어 올리기로 했습니다(사용자 결정). 직접 올린 썸네일은 자동 촬영으로 덮어쓰지 않습니다.
- 플랫폼 pod에는 브라우저를 넣지 않고, Jenkins 쪽에서 찍습니다(사용자 결정). Jenkins는 SSAFY EC2의 Docker Compose로 돌고([ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md)), 확인용 주소는 인터넷 ALB 뒤에 있습니다.
- 앱 주소는 모든 요청을 Envoy 외부 인증으로 인증 서버에 묻고, 로그인한 브라우저 쿠키가 있어야 통과합니다([ADR 0016](0016-app-host-authentication-envoy.md)). 쿠키 없이 통과하는 길은 계측 JWT로 정확한 `GET /actuator/health`·`/actuator/prometheus` 두 경로뿐입니다([ADR 0021](0021-app-monitoring-service-tokens.md)). 화면을 찍으려면 문서·머리말·정적 파일·조회 API까지 열려야 합니다.
- 확인용 배포는 Jenkins 빌드가 끝난 뒤 배포 플랫폼이 배포 정의 저장소에 커밋하고 Argo CD가 반영합니다([ADR 0014](0014-gitops-deploy-repo-argocd.md)). Jenkins 빌드가 끝난 시점에는 아직 새 화면이 떠 있지 않습니다.

## 검토한 선택지

### 앱에 들어가는 자격 증명

1. **장기 서비스 JWT를 Jenkins Credential로 둠**(ADR 0021 방식, 새 용도): 구현이 단순하지만, 경로·쿼리 제한 없이 모든 앱의 확인용 화면을 열 수 있는 토큰이 90일 동안 Jenkins에 놓입니다. 유출되면 개발 중인 모든 앱 화면과 조회 API가 열립니다. 채택하지 않습니다.
2. **인증 서버가 단기 JWT를 발급**: 플랫폼 서명키(RS256)를 그대로 쓸 수 있지만, 배포 플랫폼이 인증 서버에 발급을 요청할 서비스 간 자격 증명이 또 필요하고, Jenkins가 인증 서버 내부 경로에 닿을 수 없습니다.
3. **1회용 토큰을 DB에 저장**: 즉시 폐기할 수 있지만, 화면 하나에 요청이 수십 개라 1회용이 맞지 않고, 인증 서버의 요청마다 DB를 읽거나 캐시 무효화를 더해야 합니다. 스키마도 늘어납니다.
4. **배포 플랫폼이 HS256 촬영 토큰을 서명**(채택): 배포 플랫폼과 인증 서버만 아는 촬영 전용 비밀키 하나로, 앱 하나의 확인용 호스트에서 10분만 쓰는 토큰을 만듭니다. DB·Redis에 남기지 않습니다.

### 언제·어디서 찍나

1. **앱 Job 마지막 단계에서 Argo CD 반영을 기다렸다 찍음**: 앱 Job이 수 분 더 돌아 DEP-06이 그동안 「진행 중」이고, 촬영 실패가 배포 결과와 섞입니다.
2. **배포 플랫폼이 반영을 확인한 뒤 별도 촬영 Job을 실행**(채택): 배포 플랫폼은 이미 DEP-06에서 Argo CD 반영을 판정합니다(`DeployManifestService.devDeployStage`). 같은 판정으로 반영을 확인하고 Job을 실행하므로 앱 Job·DEP-06과 독립입니다.

### 브라우저

- **Jenkins 이미지에 Playwright를 넣음**: 이미지가 커지고, 사용자 앱 코드가 도는 브라우저가 Docker 소켓·Credential이 있는 Jenkins 컨테이너 안에서 돕니다.
- **촬영 전용 일회용 컨테이너**(채택): 공식 `mcr.microsoft.com/playwright` 이미지에 같은 버전의 `playwright-core`만 더한 이미지를 Jenkins 호스트가 처음 한 번 만들고, 촬영마다 권한 없는 컨테이너로 띄웁니다([ADR 0013](0013-ci-disposable-build-containers.md)과 같은 격리).

## 결정

### 흐름

```text
앱 Job ─ HOOK-01(성공) ─▶ 배포 플랫폼: 개발 배포 커밋 → (커밋 뒤) 촬영 대기 등록
                         배포 플랫폼: 20초마다 devDeployStage 확인(최대 10분)
                           ├ 직접 올린 썸네일 있음 · 더 새 배포 · 실패 · 시간 초과 → 찍지 않음
                           └ SUCCEEDED → 촬영 토큰 발급 → Jenkins gscode-thumbnail 실행(buildWithParameters)
Jenkins gscode-thumbnail ─ Playwright 컨테이너: 확인용 주소 열기(Bearer 촬영 토큰) → 앱 iframe 영역 WebP(바꾸지 못하면 JPEG)
                         └ HOOK-03 PUT /api/v1/webhooks/thumbnails (웹훅 토큰) → 배포 플랫폼: auto-<UUID>.webp(JPEG면 .jpg)로 등록
```

- 기다리는 배포는 배포 플랫폼 pod의 메모리에만 둡니다. pod가 재시작하면 그 배포는 찍지 않고 다음 확인용 배포에서 찍습니다. 썸네일은 꼭 있어야 하는 정보가 아니라서 지속 큐를 두지 않았습니다.
- 촬영은 확인용 배포마다 한 번입니다. 앱이 바뀌면 다음 확인용 배포에서 다시 찍어 이전 자동 썸네일을 바꿉니다.

### 촬영 토큰

- HS256 JWT. `iss=gscode-deployment`, `aud=gscode-app-capture`, `sub=thumbnail-capture`, `token_use=thumbnail_capture`, `app_id`, `host`(확인용 호스트), `iat`, `exp`(10분), 무작위 UUID `jti`. 공통 모듈 `ThumbnailCaptureJwt`(common/auth-token)가 발급·검증을 함께 정합니다. HS256 이외의 알고리즘, 10분보다 긴 유효기간, 시계 오차는 받지 않습니다.
- 비밀키는 32바이트 이상(`openssl rand -base64 48`)이고 플랫폼 JWT 키·계측 JWT와 따로입니다. 배포 플랫폼 `gscode.thumbnails.capture.key`와 인증 서버 `auth.app-access.service-tokens.thumbnail-capture-key`가 같은 환경 변수 `THUMBNAIL_CAPTURE_KEY`를 읽습니다. 비우면 배포 플랫폼은 촬영을 요청하지 않고, 인증 서버는 촬영 토큰을 모두 거절합니다.
- 운영은 SSM SecureString `<global.ssmPrefix>/service-tokens/thumbnail-capture-key`에 사람이 등록하고, 플랫폼 차트 `secrets.auth.thumbnailCaptureKey`·`secrets.deployment.thumbnailCaptureKey`를 켜 `auth-env`·`deployment-env`로 주입합니다(기본 꺼짐).
- Jenkins에는 토큰만 비밀번호 파라미터(`CAPTURE_TOKEN`, 코어 PasswordParameterDefinition)로 넘깁니다. 화면·빌드 기록에는 가려지고, 스크립트는 환경 변수로만 컨테이너에 넘기며 명령 인자·로그에 쓰지 않습니다. 비밀키는 Jenkins에 두지 않습니다.

### 인증 서버 판정 (ADR 0016 예외)

- 로그인 쿠키가 없고 `Authorization: Bearer`가 있는 요청 중, 계측 경로(`/actuator/health`, `/actuator/prometheus`)가 아닌 것은 촬영 토큰으로만 봅니다.
- 앱 배포 상태 확인(미등록·미배포·중지 404)을 먼저 하고, **확인용 주소에서만**, **GET·HEAD만**, 서명·클레임·만료가 맞고 토큰의 `host`가 요청 호스트, `app_id`가 그 주소의 앱일 때 통과합니다. 화면을 그리려면 머리말·정적 파일·조회 API가 필요하므로 경로·쿼리는 제한하지 않습니다.
- 공개 주소·다른 앱·변경 메서드·잘못된 토큰은 401이고 SSO로 보내지 않습니다. 통과한 요청도 Authorization·인증 쿠키를 지우고 회원 ID 헤더를 빈 값으로 덮어써 앱에 넘깁니다.

### 촬영 컨테이너

- 창 1280×859, 머리말(59px) 아래 iframe(앱) 영역 1280×800만 찍습니다. 머리말이 없으면 화면 위쪽 1280×800을 찍습니다. `load` 뒤 네트워크가 조용해질 때까지 최대 20초, 그다음 1.5초를 기다립니다.
- 형식은 WebP(품질 0.8)입니다(S15P31A406-361). Playwright는 WebP로 찍지 못하므로 PNG로 찍고, 같은 Chromium의 새 컨텍스트 빈 페이지(`about:blank`)에서 canvas `toDataURL('image/webp', 0.8)`로 바꿉니다. 앱 페이지의 CSP·iframe·요청 가로채기에 영향받지 않고 네트워크도 쓰지 않으며, 새 도구(sharp, cwebp 등)를 더하지 않습니다. 바꾸지 못하면 로그를 남기고 예전처럼 JPEG(품질 80)로 다시 찍어 올립니다. `ci/thumbnail.sh`는 매직 바이트(WebP `RIFF????WEBP`, JPEG `ff d8 ff`)로 형식을 정해 `image/webp`·`image/jpeg`로 올립니다. 이미 찍은 JPEG 썸네일은 그대로 둡니다.
- 크기: 정적 대시보드 화면(KPI 카드·막대·선 그래프·표, 1280×800) 하나를 같은 촬영 컨테이너로 찍어 비교하면 JPEG(품질 80) 69,096바이트, WebP(품질 0.8) 32,300바이트로 약 53% 줄었고, 눈으로 보이는 화질 차이는 없었습니다. 운영 자동 썸네일은 JPEG로 장당 24~68KB(평균 약 45KB)였습니다.
- 토큰은 확인용 주소와 같은 출처 요청에만 붙이고, 다른 출처 요청은 막습니다(외부로 토큰이 새지 않게, 사내 표준상 외부 CDN을 쓰지 않음). 서비스 워커는 막습니다.
- `--cap-drop ALL`, `no-new-privileges`, 비루트(`pwuser`), CPU 1·메모리 1GiB·pids 512, 180초 시간 제한. Docker 소켓·Credential·Jenkins 폴더를 주지 않고, 결과는 표준 출력으로 받습니다. 권한이 없어 Chromium 샌드박스는 쓰지 않으므로(Playwright 기본값), 렌더러가 뚫려도 닿는 곳은 이 컨테이너와 그 앱의 10분 토큰뿐입니다.
- 로컬 E2E(`*.gscode.localhost`)는 `THUMBNAIL_HOST_RESOLVER_RULES`로 Chromium이 호스트의 Envoy Gateway를 찾게 하고, mkcert 인증서라 `.localhost`일 때만 인증서 확인을 끕니다.
- 촬영이 실패하면 촬영 Job만 UNSTABLE입니다. 앱 Job·DEP-06·배포 결과에는 영향이 없습니다.

### 결과 수신 (HOOK-03)

- `PUT /api/v1/webhooks/thumbnails`(multipart `projectId`, `requestId`, `file`), 헤더 `X-GSCode-Webhook-Token`(HOOK-01과 같은 웹훅 토큰). PNG·JPEG·WebP 2MB 이하만 받습니다.
- 배포 ID의 프로젝트가 다르거나 앱이 없으면 무시하고, 직접 올린(`manual-`) 썸네일이 있으면 바꾸지 않습니다. 이런 경우도 204라 Jenkins가 다시 보내지 않습니다.

### 바로 찍기 (PROJ-15, S15P31A406-291 후속)

- 앱 상세의 「자동으로 찍기」를 담당 현업자·관리자가 누르면 Argo CD 반영을 기다리지 않고 같은 촬영 Job을 바로 실행합니다. 촬영 토큰·컨테이너·HOOK-03은 위와 같습니다.
- 사용자가 고른 것이므로 결과는 직접 올린 썸네일도 바꿉니다. 이 요청의 요청 ID는 배포 ID 형식을 지키면서 16진수 32자리를 요청 시각(8자리)과 촬영 비밀키로 만든 HMAC-SHA256 서명(24자리, 프로젝트 ID·요청 시각·요청할 때의 썸네일 키를 묶음)으로 채웁니다. HOOK-03은 서명이 맞고 15분 안이며 썸네일이 요청할 때와 같을 때만 직접 올린 썸네일을 바꿉니다. Jenkins 촬영 Job·`ci/thumbnail.sh`는 바꾸지 않습니다.
- DB에 요청을 남기는 방식(스키마 변경)과 요청 ID에 표시만 붙이는 방식(웹훅 토큰만으로 위조 가능)은 채택하지 않았습니다. 서명은 어느 pod가 결과를 받아도 같은 키로 확인합니다.
- 현업자 AI 도구도 같은 요청을 MCP 도구 `capture_thumbnail`로 부릅니다(S15P31A406-298). 권한·쿨다운·결과 처리는 포털 버튼과 같고, 이미지 파일을 주고받는 PROJ-12~14는 MCP에서 뺍니다.

## 보안 분석

| 유출된 것 | 영향 | 대응 |
| --- | --- | --- |
| 촬영 토큰 하나 | 그 앱의 확인용 화면·조회 API를 최대 10분 읽기(GET·HEAD). 공개 주소·다른 앱·변경 요청은 불가 | 10분 뒤 자동 만료. 앱이 받는 요청에는 회원 ID가 없어 사용자로 행세할 수 없음 |
| 웹훅 토큰(기존) | 위조 빌드 결과(HOOK-01)와 함께, 자동 썸네일을 아무 이미지로 바꿀 수 있음. 직접 올린 썸네일은 못 바꿈(바로 찍기 요청 ID는 촬영 비밀키 서명이 있어야 하고, 사용자가 요청한 뒤 15분 안의 Jenkins 빌드 파라미터에만 있음) | 기존 웹훅 토큰 교체 절차. 이미지는 형식·크기 검사, 응답은 nosniff·CSP sandbox |
| 촬영 비밀키 | **모든 앱의 확인용 화면**을 읽는 촬영 토큰을 위조할 수 있음 | 비밀키는 배포 플랫폼·인증 서버 pod에만 두고 Jenkins·Git·로그에 두지 않음. 의심되면 SSM 값을 새로 만들어 두 서버를 다시 시작(아래). 플랫폼 JWT 키와 분리돼 있어 사용자 토큰은 영향 없음 |

- 비밀키 교체: `openssl rand -base64 48`로 새 값을 SSM `service-tokens/thumbnail-capture-key`에 덮어쓰고, ExternalSecret 동기화 뒤 인증 서버와 배포 플랫폼 pod를 다시 시작합니다. 두 서버가 다른 키를 읽는 동안에는 촬영만 실패(401)하고 다음 확인용 배포에서 다시 찍습니다. 자동 교체는 두지 않습니다.
- 찍힌 화면은 개발 중인 화면일 수 있으므로, 운영 중이 아닌 앱의 썸네일은 확인용 주소를 열 수 있는 사람(담당 현업자·승인자·관리자)에게만 보입니다(PROJ-12). 운영 중인 앱은 로그인한 사용자 모두가 봅니다.

## 영향

- 새 도구: Playwright(`mcr.microsoft.com/playwright:v1.64.1-noble`, `playwright-core@1.64.1`)를 CI 촬영 컨테이너에서만 씁니다. (2026-11-09: [ADR 0052](0052-template-e2e-playwright.md)로 표준 템플릿의 E2E 테스트에도 같은 이미지와 버전을 씁니다. 버전은 `infra/jenkins/ci/lib.sh`의 `PLAYWRIGHT_VERSION`, 템플릿의 `@playwright/test`와 함께 올립니다.) 앱·플랫폼 런타임에는 넣지 않습니다. 이미지가 약 2GB라 Jenkins 호스트 디스크를 그만큼 씁니다. 버전을 올릴 때는 Dockerfile의 이미지 태그와 `playwright-core` 버전을 함께 바꿉니다(이미지 이름에 Dockerfile 해시가 붙어 바뀌면 다시 만듦).
- 운영 반영(사람이 할 일): ① SSM `service-tokens/thumbnail-capture-key` 등록, ② 플랫폼 차트 `secrets.auth.thumbnailCaptureKey`·`secrets.deployment.thumbnailCaptureKey`를 true로 바꾸는 커밋과 릴리스, ③ Ansible `jenkins.yml`로 Jenkins 이미지 다시 만들기(새 Job `gscode-thumbnail`, `ci/thumbnail*`), ④ Jenkins 호스트에서 확인용 주소(ALB)로 나가는 HTTPS가 열려 있는지 확인. 비밀키가 없으면 자동 촬영만 꺼지고 직접 올리기는 그대로입니다.
- 운영 반영 상태(2026-10-28): ① SSM 등록, ② 차트 켜기 완료. ③ Ansible 재적용과 ④ 확인은 사람이 진행합니다.
- WebP 전환(S15P31A406-361) 운영 반영(사람이 할 일): 바뀐 파일은 기존 `ci/thumbnail.sh`·`ci/thumbnail/capture.mjs`뿐이고 새 Job·비밀값은 없습니다. 라즈베리파이의 저장소를 동기화하고 Ansible `jenkins.yml`을 실행하면 Jenkins 이미지를 다시 만들고 컨테이너를 한 번 다시 띄웁니다. 절차는 [Jenkins README](../../../../infra/jenkins/README.md#썸네일-촬영-job-s15p31a406-261)에 있습니다.
- 첫 화면이 POST API를 부르거나 회원 ID를 요구하면 오류 상태로 찍힐 수 있습니다. 그때는 담당 현업자가 직접 올리면 자동 촬영이 더는 바꾸지 않습니다.
- 확인용 배포가 몰리면 Jenkins 실행기(2개)를 촬영 Job도 함께 씁니다. 촬영은 보통 수십 초입니다.
