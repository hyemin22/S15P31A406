# policies

개발 규칙 G-01~의 **첫 규칙 묶음 원본**입니다. 사용자 프로젝트에는 복사하지 않습니다. AI는 MCP 도구 `get_rules`·`get_rule`(API RULE-01·02)로 규칙을 받고, Jenkins는 같은 묶음 버전으로 판정합니다.

> 규칙의 원본은 운영 관리입니다([ADR 0025](../../docs/wiki/02-architecture/adr/0025-rules-managed-in-ops-check-ref.md)). 관리자가 운영 관리 「개발 규칙」 화면에서 고쳐 새 묶음 버전으로 발행하고, 지난 버전으로 되돌리거나 지난 버전을 지웁니다. 이 폴더는 새 환경을 준비할 때 `./gradlew :deployment:publishRules -PpolicyVersion=policy-v1.0`으로 첫 묶음을 올릴 때만 씁니다. 발행된 규칙과 이 폴더는 달라질 수 있으며, 이 폴더를 고쳐도 운영 중인 규칙은 바뀌지 않습니다. 운영 관리 편집기도 아래 형식을 그대로 씁니다.

```text
policies/
├── common/       # 모든 앱에 적용 (G-01~G-05, G-07, G-08, G-13)
├── frontend/     # 프론트엔드 코드에 적용 (G-09)
└── backend/      # 백엔드 코드에 적용 (G-06, G-10~G-12, G-14)
```

규칙 목록과 실패 메시지 형식은 [정책과 규칙](../../docs/wiki/02-architecture/guardrail-design.md#정책과-규칙)에 있습니다.

## 규칙 파일 형식

규칙 하나에 파일 하나(`<폴더>/<ID>.md`)를 둡니다. 맨 위에 머리말을 두고, 본문은 정해진 절만 씁니다.

```markdown
---
id: G-01
title: 비밀정보를 코드에 넣지 않는다
version: 1
severity: BLOCK
app_types: [frontend, fullstack]
summary: 한두 문장 요약
auto_fix_allowed: false
---

## 규칙
## 이유
## 지키는 예시
## 어기는 예시
## 고치는 방법
```

| 머리말 | 내용 | `get_rules`·`get_rule` 응답 |
| --- | --- | --- |
| `id` | `G-` 뒤에 두 자리 숫자. 파일 이름과 같아야 합니다. | `rule_id` |
| `title` | 한 줄 제목 | `title` |
| `version` | 규칙 내용이 바뀔 때마다 1씩 올리는 정수 | `rule_version` |
| `severity` | `BLOCK`(배포 차단), `WARN`(경고), `INFO`(안내) | `severity` |
| `app_types` | 적용하는 앱 형태. `frontend`, `fullstack` 중 하나 이상 | `scope[]` |
| `summary` | `get_rules` 목록에 보여 줄 요약 | `summary` |
| `auto_fix_allowed` | AI가 사용자에게 묻지 않고 고쳐도 되는지 | `remediation.auto_fix_allowed` |
| `auto_check`(선택) | Jenkins 자동 검사를 켤지. `true`·`false`, 없으면 `false`. 마지막 검사 버전에 검사 구현이 있는 규칙만 `true`로 쓸 수 있습니다. | 없음(AI에게 주지 않음) |

| 본문 절 | `get_rule` 응답 |
| --- | --- |
| `## 규칙`, `## 이유` | `text` |
| `## 지키는 예시` | `examples.valid` |
| `## 어기는 예시` | `examples.invalid` |
| `## 고치는 방법` | `remediation.message` |

규칙 묶음의 버전(`policy_set_version`)은 파일에 적지 않습니다. 운영 관리에서 발행할 때 서버가 정합니다(`policy-v1.0` 다음 `policy-v1.1`). 운영 관리는 규칙 내용을 바꾸면서 `version`을 올리지 않은 초안을 거절합니다.

묶음마다 Jenkins **검사 버전**(`checkRef`)이 있습니다. 운영 관리에서 발행하면 Jenkins가 지원하는 마지막 검사 버전이 붙습니다. 그 검사 버전에 검사 구현이 있고 `auto_check: true`인 규칙은 「자동 검사」, 나머지는 「AI 안내만」입니다. 관리자는 운영 관리 화면에서 규칙마다 자동 검사를 켜고 끌 수 있고, 바꾼 값은 발행되는 파일의 `auto_check`에 남습니다. 새로 추가한 규칙은 Jenkins에 새 검사 구현을 배포하기 전까지 AI 안내만 합니다.

## 쓰지 않는 것

- **탐지 방법**: 검사가 위반을 찾는 방법(정규식, 검사 대상 파일, 기준값)은 적지 않습니다. 규칙 파일은 AI에게 그대로 전달되므로, 탐지 방법이 들어가면 AI가 검사를 피하는 코드를 쓸 수 있습니다. 탐지 방법은 `checks/`에만 둡니다.
- **실제 비밀정보와 사내 주소**: 예시에는 `<실제 키 값>` 같은 자리 표시만 씁니다.

머리말은 `키: 값`과 `키: [값, 값]` 형식만 씁니다. 형식은 `development-guardrail/tests/policies/`의 테스트가 확인합니다.
