# rules (개발 규칙 공통 모듈)

AI가 MCP 도구 `get_rules`·`get_rule`(API RULE-01·02)로 받는 개발 규칙의 파일 형식, 검증, S3 저장 형식을 한곳에 둔 라이브러리입니다. 원본은 Git의 `development-guardrail/policies/`이고, master에 병합되면 CI가 업로드 도구(`:deployment:publishRules`)로 S3 `rules/`에 버전 없이 덮어씁니다. 배포 플랫폼(`deployment/backend`)과 운영 관리(`ops/backend`)는 읽기만 합니다. 배경과 결정은 [ADR 0040](../../docs/wiki/02-architecture/adr/0040-rules-from-git-separate-from-jenkins.md)에 있습니다.

- 실행 앱이 아닌 라이브러리입니다. Spring Boot 플러그인은 쓰지 않고, 의존성 버전만 Spring Boot BOM에 맞춥니다.
- 패키지: `kr.co.gscode.common.rules`

## 들어 있는 것

| 이름 | 하는 일 |
| --- | --- |
| `RuleFileParser` | 규칙 파일([`policies/README.md`](../../development-guardrail/policies/README.md) 형식)을 RULE-02 응답으로 읽습니다. 틀리면 이유를 담은 `RuleFormatException`을 던집니다. |
| `DeployedRules` | 지금 규칙 읽기(`rules/manifest.json`의 파일 목록·커밋·시각, 규칙 원문)와 업로드(검증 → 규칙 파일 → 목록 → 목록에 없는 이전 파일 삭제) |
| `RuleBundles` | 파일 검증(경로, 크기, 머리말·절, ID-파일 이름, 중복). 아래 묶음 읽기는 운영 관리 편집 기능을 지우면(S15P31A406-437) 함께 지웁니다. 묶음 검증(경로, 크기, 머리말·절, ID-파일 이름, 중복)과 읽기(`current.json`, `policies/<버전>/manifest.json`, 규칙 원문) |
| `RuleBundleWriter` | 새 묶음 발행(파일 → 묶음 목록 → `current.json` 순서, 같은 버전은 덮어쓰지 않음), 현재 버전 바꾸기(되돌리기), 지난 묶음 지우기(현재 버전은 거절, `deleted.json`을 남겨 이름을 다시 쓰지 않음) |
| `RuleChecks` | 이전 묶음의 검사 버전(`checkRef`)별 규칙. Jenkins는 더 이상 쓰지 않고(ADR 0040), 운영 관리 편집 기능과 함께 지웁니다. |
| `PolicyManifest` | 묶음 목록. `checkRef`(검사 버전, 없으면 묶음 버전), `checkedRuleIds`, `basedOn`, `publishedAt`, `publishedBy` |
| `S3RuleStore`, `RuleStorageProperties` | S3·SeaweedFS 저장소(`gscode.rules.*`, 환경 변수 `RULES_*`). 쓰는 앱이 빈으로 등록합니다. |
| `MemoryRuleStore`, `TestRuleFiles` (testFixtures) | 테스트용 메모리 저장소와 Git 규칙 파일 읽기 |

`S3RuleStore.read`는 없는 객체(404, `NoSuchKey`)만 `null`로 보고, 403 같은 다른 오류는 그대로 던져 권한 문제를 숨기지 않습니다. S3는 요청자에게 버킷의 `s3:ListBucket` 권한이 없으면 없는 객체에 404 대신 403을 주므로, 읽는 역할에는 `s3:prefix` 조건 없는 `ListBucket`이 필요합니다([`s3.tf`](../../infra/terraform/platform/s3.tf)의 `ops_rules_management`). 로컬 SeaweedFS는 이 차이가 드러나지 않습니다.

## 테스트

```sh
./gradlew :rules:test   # SeaweedFS 테스트는 Docker가 필요합니다(Testcontainers).
```
