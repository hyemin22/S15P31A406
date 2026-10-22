# policies

개발 규칙 G-01~의 원본입니다. 사용자 프로젝트에는 복사하지 않습니다. AI는 MCP 도구 `get_rules`·`get_rule`(API RULE-01·02)로 규칙을 받고, Jenkins는 같은 버전의 규칙으로 판정합니다.

```text
policies/
├── common/       # 모든 앱에 적용 (G-01~G-05, G-07, G-08)
├── frontend/     # 프론트엔드 코드에 적용 (G-09)
└── backend/      # 백엔드 코드에 적용 (G-06, G-10)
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

| 본문 절 | `get_rule` 응답 |
| --- | --- |
| `## 규칙`, `## 이유` | `text` |
| `## 지키는 예시` | `examples.valid` |
| `## 어기는 예시` | `examples.invalid` |
| `## 고치는 방법` | `remediation.message` |

규칙 묶음의 버전(`policy_set_version`)은 파일에 적지 않습니다. 규칙 묶음을 중앙에 올릴 때 정합니다.

## 쓰지 않는 것

- **탐지 방법**: 검사가 위반을 찾는 방법(정규식, 검사 대상 파일, 기준값)은 적지 않습니다. 규칙 파일은 AI에게 그대로 전달되므로, 탐지 방법이 들어가면 AI가 검사를 피하는 코드를 쓸 수 있습니다. 탐지 방법은 `checks/`에만 둡니다.
- **실제 비밀정보와 사내 주소**: 예시에는 `<실제 키 값>` 같은 자리 표시만 씁니다.

머리말은 `키: 값`과 `키: [값, 값]` 형식만 씁니다. 형식은 `development-guardrail/tests/policies/`의 테스트가 확인합니다.
