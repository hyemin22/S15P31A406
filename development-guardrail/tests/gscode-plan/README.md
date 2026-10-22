# GSCode 기획 Skill (`gscode-plan`) — MVP

비개발 사내 직원이 Claude Desktop Code 대화 안에서 **선택만으로** 업무 앱·대시보드를 기획하고, 승인한 기획으로 GSCode 배포 플랫폼에 프로젝트 생성을 요청하도록 돕는 Skill이다.

> **현재 상태:** GSCode 플러그인에 등록된 배포 플랫폼 MCP 서버에 바로 연결해 쓴다. 도구 계약은 `contracts/`에 PROVISIONAL로 정리돼 있다.

## 주요 기능
- **대화형 기획** — `AskUserQuestion`으로 한 번에 하나씩, 선택지 2~4개로 묻는다. 요청에서 알 수 있거나 AI가 정할 수 있는 값은 묻지 않는다.
- **HTML 화면 미리보기** — 기능 예시와 디자인 시안 A·B·C를 HTML 한 장으로 만들어 Claude Desktop의 Preview에 띄우고, 같은 파일만 갱신한다(샘플 수치).
- **자료 질문 두 개** — AI가 요청을 보고 쓸 자료를 짐작해 맞는지 확인하고, 앱에서 입력하거나 올릴 것이 있는지만 묻는다. 기간·반영 주기·실적 기준·이용 범위 같은 나머지는 AI가 정하고 확정 요약표에 '자동'으로 표시한다. 이용 범위와 앱 공개 범위는 항상 전체 공개다.
- **확정과 생성 승인을 한 번에** — "확정하고 프로젝트를 만들까요?"에서 `이대로 만들기`를 고르면 PLAN 초안을 쓰고 바로 `create_project`로 생성을 **요청**한다. 기존 `PLAN.md`는 덮어쓰지 않고 `PLAN.draft.md`(`-2`, `-3`…)로 저장한다. GitLab 저장소를 직접 만들지 않는다.
- **생성 뒤 안내** — 생성 상태를 한 번만 확인하고, 사내 개인 메일로 온 GitLab 초대를 수락하라고 짧게 안내한다.
- **생성 요청 검증 처리** — 입력값 검증에서 거절되면 문제 항목만 보완한다. 기술 문제는 플랫폼 규칙대로 고치고, 업무 선택(앱 이름)만 묻는다.

## 구성
| 경로 (저장소 기준) | 내용 |
| --- | --- |
| `development-guardrail/plugins/gscode/skills/gscode-plan/` | Skill 원본: `SKILL.md`, `references/`(질문 흐름·응답 형식·생성 검증 규칙), `scripts/preview.ps1`, `assets/` |
| `development-guardrail/tests/gscode-plan/contracts/` | Skill이 쓰는 MCP 도구 계약 초안, 기획 필드 계약, 생성 검증 확인 목록 — 모두 PROVISIONAL |
| `development-guardrail/tests/gscode-plan/docs/userflow.html` | 기획 유저 플로우 다이어그램(브라우저로 열기) |
| `development-guardrail/tests/gscode-plan/tests/` | 실제 Claude 행동을 직접 확인하는 수동 체크리스트(`agent-*.md`) |

이 README와 `contracts/`, `tests/` 안의 문서에 나오는 `skills/gscode-plan/…` 경로는 위 플러그인 안의 스킬 폴더를 뜻한다.

## Claude Desktop Code에서 사용
스킬은 GSCode 플러그인에 들어 있다. 저장소 루트에서 플러그인 마켓플레이스를 추가하고 설치한다([플러그인 안내](../../plugins/README.md)).

```bash
claude plugin marketplace add ./development-guardrail/plugins
```

```bash
claude plugin install gscode@gscode
```

새 세션에서 "영업 실적 대시보드를 만들고 싶어요"처럼 자연어로 요청하면 Skill이 선택된다.

HTML 미리보기는 Windows PowerShell 스크립트로 시스템 임시 폴더에 만들고, 기획이 끝나면 지운다.

## 알려진 제약
- `create_project`의 전체 공개 `visibility` 실제 값, `template_id` 조회 경로, 앱 유형 대응표, PLAN 크기 제한은 배포 플랫폼팀 계약을 따른다.
- 생성 입력 검증(Spring Validation) 오류 응답 형식이 계약 전이다. 후보 형식만 해석하고 그 밖은 멈춘다 — 확인 목록 `contracts/create-project-validation.md`.
- 자료 승인 상태값(`access_status`, `allowed_operations`)과 "미승인 자료를 샘플 자료로 대신해 개발" 정책이 정해지지 않았다.
- 생성 승인은 Skill 동작 규칙이며 서버가 검증할 수 있는 승인 기록은 없다.
