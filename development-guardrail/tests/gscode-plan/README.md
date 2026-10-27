# GSCode 기획 Skill (`gscode-plan`) — MVP

비개발 사내 직원이 Claude Code·Codex 대화 안에서 **선택만으로** 업무 앱·대시보드를 기획하고, 승인한 기획으로 GSCode 배포 플랫폼에 프로젝트 생성을 요청하도록 돕는 Skill이다.

> **현재 상태:** 실제 배포 플랫폼 MCP 계약(`contracts/mcp-tools.md`)에 맞췄고, GSCode 플러그인에 등록된 플랫폼 MCP 서버에 바로 연결해 쓴다. 로컬로 띄운 실제 플랫폼에서 조회 도구(`list_projects`·`list_templates`·`list_data_sources`·`check_project_name`)와 `create_project` 입력 거절을 확인했다. 실제 프로젝트 생성(정상 `create_project`)과 GitLab 초대 수락 흐름은 아직 실제로 해 보지 않았다.

## 주요 기능
- **대화형 기획** — 한 번에 하나씩, 선택지 2~4개로 묻는다. Claude는 `AskUserQuestion`, 선택 도구가 없는 Codex에서는 같은 질문을 채팅 번호형 선택지로 묻는다. 요청에서 알 수 있거나 AI가 정할 수 있는 값은 묻지 않는다.
- **HTML 화면 미리보기** — 기능 예시와 디자인 시안 A·B·C를 HTML 한 장으로 만들어 같은 파일만 갱신한다(샘플 수치). Claude Desktop은 앱 안 Preview, Codex 앱은 앱 내 브라우저에 띄우고, 열 수 없으면 링크나 파일 위치를 안내한다.
- **자료 질문 두 개** — AI가 요청을 보고 쓸 자료를 짐작해 맞는지 확인하고, 앱에서 입력하거나 올릴 것이 있는지만 묻는다. 요청한 지표와 의미가 다른 자료로 바꾸려면 차이를 설명하고 확인받으며, 외부 자료는 제공기관·의미·주요 항목·공식 링크·인증·이용 조건을 확인한 만큼만 안내한다. 화면 표시 세부는 AI가 정해 확정 요약표에 '자동'으로, 기간·반영 주기·실적 기준·이용 범위·수정하는 사람은 '추천'으로 표시하고 확정 질문에서 한 번에 확인받는다. 앱은 사내 전용이다.
- **확정과 생성 승인을 한 번에** — "확정하고 프로젝트를 만들까요?"에서 `이대로 만들기`를 고르면 PLAN 초안을 쓰고 바로 `create_project`로 생성을 **요청**한다. 기존 `PLAN.md`는 덮어쓰지 않고 `PLAN.draft.md`(`-2`, `-3`…)로 저장한다. GitLab 저장소를 직접 만들지 않는다.
- **생성 뒤 안내** — 저장소 주소가 없으면 `get_project`로 한 번만 다시 읽고, 회사 이메일로 온 GitLab 초대를 수락하라고 안내한다. 수락이 확인되기 전에는 개발을 시작하지 않는다.
- **직접 입력** — 모든 질문에서 선택지 밖의 내용을 입력할 수 있고, 입력한 글 그대로 기획서에 기록한다. 직접 입력한 기능은 화면 미리보기에도 나타난다.
- **생성 요청 검증 처리** — 입력값 검증에서 거절되면 문제 항목만 보완한다. 기술 문제는 플랫폼 규칙대로 고치고, 업무 선택(이름)만 묻는다. 승인 범위를 벗어나면 다시 승인받는다.

## 구성
| 경로 (저장소 기준) | 내용 |
| --- | --- |
| `development-guardrail/plugins/gscode/skills/gscode-plan/` | Skill 원본: `SKILL.md`, `references/`(질문 흐름·응답 형식·생성 검증 규칙·클라이언트별 표시), `scripts/preview.ps1`, `assets/`, `agents/openai.yaml`(Codex 표시 정보) |
| `development-guardrail/tests/gscode-plan/contracts/` | 실제 배포 플랫폼 MCP 계약(`mcp-tools.md`)과 기획 필드 계약(`planning-ui.md`) |
| `development-guardrail/tests/gscode-plan/docs/userflow.html` | 기획 유저 플로우 다이어그램(브라우저로 열기) |
| `development-guardrail/tests/gscode-plan/tests/` | 실제 Claude 행동을 사람이 직접 확인하는 체크리스트(`agent-planning-ux.md`) |

이 README와 `contracts/`, `tests/` 안의 문서에 나오는 `skills/gscode-plan/…` 경로는 위 플러그인 안의 스킬 폴더를 뜻한다.

## 사용 (Claude Code · Codex)
스킬은 GSCode 플러그인에 들어 있다. 저장소 루트에서 플러그인 마켓플레이스를 추가하고 설치한다([플러그인 안내](../../plugins/README.md)).

```bash
claude plugin marketplace add ./development-guardrail/plugins
```

```bash
claude plugin install gscode@gscode
```

새 세션에서 "영업 실적 대시보드를 만들고 싶어요"처럼 자연어로 요청하면 스킬이 선택된다. Codex에서 직접 부를 때는 `$gscode-plan`.

기획 로직(질문 순서·문구·선택지, 자료 질문, PLAN, 승인·생성 규칙)은 하나이고, 화면에 보여 주는 방법만 다르다(`skills/gscode-plan/references/clients.md`).

| | Claude Code / Desktop | Codex 앱 (기본 모드) | Codex Plan 모드 | Codex CLI |
| --- | --- | --- | --- | --- |
| 질문 | AskUserQuestion | 채팅 번호형 선택지 | 한 개 고르기는 `request_user_input`, 여러 개 고르기는 번호형 | 채팅 번호형 선택지 |
| 답하기 | 선택 또는 직접 입력 | 번호(`2`, `1, 3`), 라벨, 직접 입력 | 선택 또는 직접 입력 | 번호, 라벨, 직접 입력 |
| 미리보기 | 앱 안 Preview, 같은 탭 갱신 | 앱 내 브라우저 탭 하나를 다시 불러옴 (안 되면 링크) | 왼쪽과 같음 | 파일 위치 한 줄 안내 |

HTML 미리보기는 Windows PowerShell 스크립트로 세션 작업 폴더 안에 만든다. Claude Desktop은 작업 폴더 밖 파일을 열지 못한다. 기획이 끝나도 남겨 두고, 사용자가 지우라고 할 때만 지운다. PowerShell이 없는 환경(macOS·Linux)에서는 미리보기 없이 글로 설명한다.

## 알려진 제약
- 기획 스킬은 `gscode.yaml`을 쓰지 않는다. 앱이 쓰는 회사 데이터는 개발 중인 AI가 회사 규칙 G-02에 따라 `data`에 선언하고, 데이터 사용 승인의 원본은 플랫폼에 등록된 앱 데이터(`get_project`의 `dataSources`)다(10.27, S15P31A406-268).
- 자료 승인 상태값과 "미승인 자료를 샘플 자료로 대신해 개발" 정책이 정해지지 않았다.
- 생성 승인은 Skill 동작 규칙이며 서버가 검증할 수 있는 승인 기록은 없다.
