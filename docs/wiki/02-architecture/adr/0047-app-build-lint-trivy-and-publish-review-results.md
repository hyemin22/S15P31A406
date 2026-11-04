# 0047. 확인용 배포 빌드에서 Lint·Trivy로 확실한 위반을 막고, 공개 요청 때 Trivy를 다시 돌려 거버넌스 RAG 결과와 함께 공개 요청에 남겨 승인자가 판단한다

- 상태: 제안 (판정 원칙·검사 시점·결과 저장·세부 기준은 2026-11-04 팀 합의, 리뷰 뒤 채택)
- 날짜: 2026-11-04
- 결정자: 정예준, 팀 논의
- 관련: S15P31A406-505(설계), S15P31A406-76(구현), 거버넌스 RAG S15P31A406-489, [ADR 0044](0044-governance-rag-plan-review-local-embedding.md)(결정 1·2 일부 변경), [ADR 0040](0040-rules-from-git-separate-from-jenkins.md), [ADR 0011](0011-promote-dev-pod-on-approval.md), [ADR 0013](0013-ci-disposable-build-containers.md), [ADR 0029](0029-thumbnail-capture-token-playwright.md), 개발 규칙 G-01·G-07·G-08·G-15

## 배경

- 요구사항은 Jenkins 빌드에서 테스트·Lint·Trivy 보안 검사를 하고, Critical·High 취약점은 실패, Medium 이하는 경고로 두는 것이다([기능 명세](../../01-project/feature-spec.md)).
- 지금 앱 파이프라인(`gscode-pipeline`)은 Verify(구조 G-04, 마이그레이션 G-14) → Build → Test(G-05) → Push Image만 실행한다. 개발 규칙 G-07(취약점)·G-08(Lint)·G-01(비밀정보)·G-15(고유식별정보)는 있지만 Jenkins가 판정하지 않는다.
- 공개 요청은 확인용 배포에서 만든 이미지를 다시 빌드하지 않고 승격한다(ADR 0011). 그래서 코드 검사는 확인용 배포 빌드에서 한 번 하면 공개할 버전에도 그대로 맞는다. 다만 취약점 DB는 매일 바뀌므로, 확인용 배포 때 통과한 이미지에도 공개 요청 시점에 새 취약점이 알려져 있을 수 있다.
- 거버넌스 RAG(ADR 0044)는 공개 요청 때 PLAN.md를 검사해 `FAIL`이면 공개 요청을 받지 않는다. 그러면 법률 검토나 동의서로 해결할 수 있는 경우에도 승인자가 판단할 기회가 없다. 같은 버전으로 다시 요청해도 같은 PLAN.md라 또 거절된다.
- 법률 검토나 동의서가 필요한 앱은 승인자가 보완 요청으로 돌려보내고, 문의 게시판으로 절차를 진행한 뒤 같은 버전으로 다시 공개 요청할 수 있다(DEP-02는 같은 버전 재요청을 받는다, S15P31A406-423).

## 검토한 선택지

### 검사 시점

1. 공개 요청 때만 Lint·Trivy를 돌린다: 검사가 한 번이다 / 현업자가 다 만든 뒤에야 위반을 알고, 고치려면 확인용 배포부터 다시 해야 한다.
2. 확인용 배포 빌드에서만 돌린다: 현업자가 빌드 실패로 바로 고친다 / 확인용 배포 뒤 공개 요청까지 새로 알려진 취약점을 승인자가 모른다.
3. **확인용 배포 빌드에서 Lint·Trivy를 모두 돌리고, 공개 요청 때 Trivy만 다시 돌린다**: 확실한 위반은 현업자가 개발 중에 고치고, 승인자는 심사 시점 기준의 취약점을 본다 / Jenkins Job과 결과 저장이 하나씩 늘어난다.

### 실패로 볼 범위

1. 검사 도구가 찾은 것은 모두 실패: 단순하다 / 고칠 수 없는 취약점이나 오탐 때문에 현업자가 막힌다. 막히면 검사를 피하는 코드를 쓰게 된다.
2. **확실한 위반만 실패, 애매한 것은 경고로 남기고 승인자와 거버넌스 RAG에 맡긴다**: 현업자가 스스로 고칠 수 있는 것만 막는다 / 경고를 사람이 봐야 한다.

### 거버넌스 RAG `FAIL`

1. 지금처럼 공개 요청을 받지 않는다(ADR 0044 결정 1): 검사를 건너뛸 수 없다 / 법률 검토·동의서로 해결되는 경우도 승인자에게 가지 못한다.
2. **공개 요청을 받고 결과를 남겨 승인자가 판단한다**: 승인자가 근거와 함께 보고 승인·보완 요청을 고른다 / 승인자가 `FAIL`을 놓치지 않도록 화면에서 눈에 띄게 보여 줘야 한다.

### 결과 저장

1. 별도 결과 테이블: 검사 이력을 여러 건 남길 수 있다 / 공개 요청 하나에 검사 결과는 하나라 테이블이 늘 필요하지는 않다.
2. **`publish_request`에 Trivy 결과 컬럼과 RAG 결과 컬럼을 하나씩 더한다**: 승인 상세(APR-02)가 요청과 함께 바로 읽는다 / 결과 모양을 JSON으로 정해 두고 지켜야 한다.

## 결정

### 1. 확인용 배포 빌드(앱 Job)에서 Lint와 Trivy를 돌리고, 확실한 위반이면 빌드를 실패시킨다

| 단계 | 검사 | 실패(빌드 중단) | 경고(빌드 계속) |
| --- | --- | --- | --- |
| Verify | Trivy 비밀정보 검사(소스) | 알려진 서비스의 API 키·토큰·비밀 키 같은 비밀정보(G-01), 형식이 확실한 주민등록번호·외국인등록번호(G-15) | 개인정보처럼 보이지만 확실하지 않은 값 |
| Lint (새 단계, Build 뒤) | 프론트엔드 oxlint·ESLint, 백엔드 ktlint (자동 수정 없이 검사만) | Lint 오류(G-08) | Lint 경고 |
| Security Scan (새 단계, Push Image 뒤) | Trivy 취약점 검사: 프론트엔드 의존성 잠금 파일, 컨테이너 앱은 올린 이미지(OS 패키지·jar) | 고칠 버전이 있는 Critical·High 취약점(G-07) | Medium 이하 취약점, 고칠 버전이 없는 Critical·High 취약점 |

- 비밀정보와 취약점은 다른 검사다. 비밀정보(G-01)는 심각도와 관계없이 찾으면 실패다. 취약점의 Critical·High는 의존성 라이브러리나 기반 이미지의 OS 패키지에 알려진 취약점(CVE)의 등급이다. 예를 들어 원격 코드 실행이 알려진 버전의 로깅·웹 프레임워크 라이브러리, 프로토타입 오염이 알려진 버전의 JavaScript 유틸리티, 기반 이미지에 들어 있는 오래된 OpenSSL 같은 것이다.
- 고칠 버전이 있으면 현업자가 버전을 올려 고칠 수 있으므로 실패다. 고칠 버전이 아직 없거나(패치 전 공개된 취약점), 배포판이 고치지 않기로 한 OS 패키지 취약점은 현업자가 고칠 수 없으므로 경고로 남기고 승인자가 본다. 기반 이미지(템플릿·`app.Dockerfile`)의 취약점은 플랫폼 팀이 기반 이미지를 올려 고친다.
- Lint를 끄는 것도 확실한 위반으로 본다. 파일 전체에서 Lint를 끄는 주석(파일 맨 위 `eslint-disable`, 파일 단위 ktlint 억제)은 실패(G-08), 줄 단위로 끄는 주석은 경고다.

- 단계 순서는 Verify → Build → Lint → Test → Push Image → Security Scan이다. 진행 상황(DEP-06)과 결과 파일(`pipeline-result.json`)의 단계 목록, 배포 백엔드의 `PipelineReport`를 함께 바꾼다.
- 이미지는 `buildx`가 만들면서 바로 올리므로 이미지 검사는 올린 뒤에 한다. 이 단계가 실패하면 빌드가 실패로 끝나 배포 플랫폼이 그 이미지를 확인용 배포에 쓰지 않는다(HOOK-01). 쓰이지 않은 이미지는 ECR 수명 주기 규칙이 지운다.
- 정적 앱은 이미지가 없으므로(OCI 아티팩트) 의존성 잠금 파일만 검사한다.
- 실패 항목은 지금과 같은 `failures.jsonl` 형식(규칙 ID, 위치, 수정 요청)으로 남긴다. 비밀정보면 `secretExposed: true`로 남겨, 이미 push된 키는 폐기하고 새로 발급하라고 안내한다. 경고는 결과 파일의 `warnings`에 남기고 빌드 로그와 검사 결과 조회(DEP-08)에서 보여 준다.
- Jenkins는 사용자 저장소의 `.trivyignore`·`trivy.yaml`을 판정에 쓰지 않는다. 검사 설정은 `infra/jenkins`가 정한다(ADR 0040, G-05).
- Lint 설정 파일은 보호 파일로 둔다. 바꾼 설정이 저장소에 들어가지 않게 하는 것이 목표다. Verify가 템플릿에서 받은 Lint 설정(`frontend/eslint.config.ts`, `frontend/.oxlintrc.json`, `.editorconfig`, `frontend/.editorconfig`, `backend/build.gradle.kts`의 ktlint 설정)이 템플릿의 내용과 다르면 실패시키고(G-04), 원래대로 되돌리라고 안내한다. 템플릿을 고쳐 Lint 설정이 바뀌면 지난 템플릿 버전의 내용도 계속 허용한다. ktlint는 Jenkins가 정한 버전으로 실행한다. 템플릿의 commit 전 Hook에도 같은 확인을 더해 commit 전에 알리지만, `--no-verify`로 건너뛸 수 있으므로 최종 판정은 Jenkins가 한다.
- Trivy는 고정 버전 이미지를 Jenkins가 띄우는 일회용 컨테이너로 실행하고(사용자 코드가 아니므로 레지스트리 읽기 자격 증명을 준다), 취약점 DB는 Jenkins 캐시 볼륨에 두고 하루 한 번 갱신한다. 갱신에 실패하면 가지고 있는 DB로 검사하고 경고를 남긴다.

### 2. 공개 요청 때 Trivy만 다시 돌려 결과를 공개 요청에 남기고, 승인자가 본다

- 공개 요청(DEP-02)을 저장한 뒤 배포 플랫폼이 새 Jenkins Job(`gscode-security-scan`)을 실행한다. 썸네일 Job(ADR 0029)처럼 앱 Job과 따로이고, 공개할 이미지(`publish_request.image_name`)와 그 커밋의 의존성 잠금 파일을 결정 1과 같은 기준으로 검사한다. Lint와 비밀정보 검사는 다시 하지 않는다(코드가 확인용 배포 때와 같다).
- 결과는 새 웹훅으로 받아 `publish_request.trivy_result`에 기록한다. 실행하면 `RUNNING`으로 두고, 결과가 오면 바꾼다.
- 이 검사는 공개 요청을 막지 않는다. 확인용 배포 뒤 새로 알려져 실패 기준에 해당하는 취약점이 있으면 승인 상세에서 눈에 띄게 보여 주고, 승인자가 보완 요청할지 정한다.
- Job이 실패하거나 30분 안에 결과가 오지 않으면 `ERROR`로 기록한다. `ERROR`는 시스템 문제이므로 승인할 수 없다(결정 4). 시스템을 고친 뒤 승인 상세의 「보안 검사 다시 하기」(새 API, 승인자)로 Trivy Job을 다시 실행해 결과를 받는다.

### 3. 거버넌스 RAG `FAIL`은 공개 요청을 막지 않고 결과를 남긴다 (ADR 0044 결정 1·2 변경)

- DEP-02는 지금처럼 요청을 저장하기 전에 PLAN.md를 검사하되, `FAIL`이어도 요청을 저장하고 결과를 `publish_request.rag_result`에 남긴다. ERR-RAG-05로 거절하지 않는다.
- 응답에 RAG 결과를 담아, AI 도구와 포털이 요청자에게 「보안 검사에서 확인이 필요한 기능이 있어 승인자가 함께 봅니다」라고 알린다.
- 판정하지 못한 경우(판정 LLM 미연결·실패·시간 초과)는 지금처럼 요청을 받지 않는다(ERR-RAG-06). 시스템 문제로 판정이 없는 요청이 승인자에게 가지 않게 하기 위해서다. 시스템을 고친 뒤 요청자가 다시 공개 요청하면 그때 다시 판정한다. PLAN.md가 없으면 지금처럼 ERR-RAG-04로 받지 않는다.
- 그래서 저장된 공개 요청의 `rag_result`는 늘 `PASS`나 `FAIL`이다. RAG 시스템의 잘못으로 `FAIL`이 나왔다면, 시스템을 고친 뒤 요청자가 요청을 취소(DEP-05)하고 다시 요청해 새 판정을 받는다.
- 승인자는 RAG 결과가 `FAIL`이어도 승인할 수 있다. 법률 검토나 동의서가 필요하면 보완 요청으로 돌려보내고, 요청자는 문의 게시판으로 절차를 진행한 뒤 같은 버전으로 다시 공개 요청한다.
- Trivy 검사(결정 2)는 RAG 결과와 관계없이 실행한다.

### 4. 승인은 Trivy와 거버넌스 RAG 결과가 모두 나온 뒤에만 한다

- 배포 승인(APR-03)은 `trivy_result.status`가 `PASS`·`WARN`·`FAIL` 중 하나이고, RAG가 켜져 있으면 `rag_result`가 있을 때만 받는다. `RUNNING`·`ERROR`이거나 결과가 없으면 새 오류 코드(409)로 거절한다. 결과가 `FAIL`이어도 결과가 있으면 승인할 수 있다.
- 보완 요청(APR-04)은 결과와 관계없이 받는다. 결과를 기다리지 않고 돌려보낼 수 있어야 하기 때문이다.
- 승인 상세는 결과가 나오기 전과 `ERROR`일 때 승인 버튼을 막고 이유를 보여 준다. `ERROR`이면 「보안 검사 다시 하기」를 보여 준다.
- RAG가 꺼진 환경(로컬 등)에서는 `rag_result`가 비어 있고 승인 조건에서 뺀다. 운영에서는 판정 LLM을 붙인 뒤 RAG를 켠다(ADR 0044).

### 5. 결과는 `publish_request`의 컬럼 두 개에 JSON으로 남긴다

| 컬럼 | 형식 | 비어 있으면(`NULL`) |
| --- | --- | --- |
| `trivy_result` | JSONB | 이 결정 전의 요청 |
| `rag_result` | JSONB | RAG가 꺼져 있었거나 이 결정 전의 요청 |

```jsonc
// trivy_result
{
  "status": "WARN",            // RUNNING, PASS, WARN, FAIL, ERROR
  "scannedAt": "2026-11-04T15:00:00+09:00",
  "trivyVersion": "0.x.y",
  "dbUpdatedAt": "2026-11-04T06:00:00+09:00",
  "summary": { "CRITICAL": 0, "HIGH": 1, "MEDIUM": 3, "LOW": 5 },
  "findings": [
    { "id": "CVE-2026-0001", "severity": "HIGH", "target": "frontend/package-lock.json",
      "package": "example-lib", "installedVersion": "1.2.0", "fixedVersion": null,
      "title": "취약점 제목", "blocking": false }
  ],
  "buildUrl": "Jenkins 빌드 주소"
}

// rag_result
{
  "status": "FAIL",            // PASS, FAIL (판정하지 못하면 요청을 저장하지 않으므로 ERROR가 없다)
  "checkedAt": "2026-11-04T15:00:00+09:00",
  "commitSha": "PLAN.md를 읽은 커밋",
  "features": [
    { "name": "기능 이름", "verdict": "FAIL", "description": "설명",
      "suggestion": "수정 제안", "citations": ["문서 제목 - 섹션 (출처)"] }
  ]
}
```

- `findings`는 심각도 순으로 최대 200건만 남기고, 나머지는 `summary`의 건수로만 보여 준다(행 크기 상한).
- `blocking`은 결정 1의 실패 기준(고칠 버전이 있는 Critical·High)에 해당하는지다. `status`는 `blocking`이 하나라도 있으면 `FAIL`, 경고만 있으면 `WARN`이다.
- 스키마 변경은 구현 MR에서 `common/db/schema.sql`과 `db-changes` 버전 문서로 한다(ADR 0026).

## 영향

- **Jenkins**: 앱 파이프라인에 Lint·Security Scan 단계를 더하고 Verify에 비밀정보 검사를 더한다. Trivy 이미지와 캐시 볼륨, 새 Job(`gscode-security-scan`)이 늘어난다. Jenkins 이미지를 다시 배포해야 반영된다(ADR 0040).
- **배포 백엔드**: `PipelineReport`·DEP-06·DEP-09가 새 단계와 `warnings`를 읽는다. DEP-02는 RAG `FAIL`을 거절하지 않고 결과를 저장한 뒤 Trivy Job을 실행한다. 새 웹훅으로 Trivy 결과를 받고, 30분이 지나도 결과가 없으면 `ERROR`로 바꾼다. APR-02가 두 결과를 돌려주고, APR-03은 결과가 나오기 전과 `ERROR`일 때 거절한다. 「보안 검사 다시 하기」 API를 더한다. API 명세와 MCP 설명(`request_release_deploy`)을 함께 고친다.
- **포털**: 승인 상세에 「보안 검사(Trivy)」와 「거버넌스 보안 검사」 결과를 보여 주고, 실패 기준 해당·RAG `FAIL`을 눈에 띄게 표시한다. 결과가 나오기 전과 `ERROR`일 때는 승인 버튼을 막는다. 요청자 화면은 요청 뒤 결과를 안내한다.
- **Lint 설정 보호**: 템플릿 버전별 Lint 설정 내용을 Jenkins가 알고 있어야 한다. 템플릿의 Lint 설정을 바꾸면 `infra/jenkins`의 허용 목록도 함께 고친다.
- **gscode-deploy 스킬**: RAG `FAIL`을 공개 요청 실패가 아니라 「승인자가 함께 볼 항목」으로 안내하고, 확인용 배포 실패 중 Lint·Trivy 실패를 규칙 ID로 고치게 한다.
- **문서**: [가드레일 설계 「검사」](../guardrail-design.md#검사-checks), [API 명세 공개 요청 보안 검사](../api-spec.md#공개-요청-보안-검사-dep-02-s15p31a406-489), [ERD](../erd.md), [화면 SEC-01·승인 상세](../../01-project/screens.md)를 구현과 함께 고친다.
- 빌드 시간이 Lint와 Trivy만큼 늘어난다. 취약점 DB 갱신에 외부 네트워크(취약점 DB 배포처)가 필요하다.
- 확인용 배포 뒤 새로 알려진 취약점이 있어도 공개를 자동으로 막지 않는다. 그 판단은 승인자가 한다.
