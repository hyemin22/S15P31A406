# GSCode 기획 Skill (`gscode-plan`) — MVP

비개발 사내 직원이 Claude Code·Codex 대화 안에서 **선택만으로** 업무 앱·대시보드를 기획하고, 승인한 기획으로 GSCode 배포 플랫폼에 프로젝트 생성을 요청하도록 돕는 Skill이다.

> **현재 상태:** 실제 배포 플랫폼 MCP 계약(`contracts/mcp-tools.md`)에 맞췄고, GSCode 플러그인에 등록된 플랫폼 MCP 서버에 바로 연결해 쓴다. 로컬 플랫폼과 Codex 앱에서 규칙·템플릿 조회, 기획 확정·프로젝트 생성, 사용자 Git 접근 확인, 개발 폴더 인계와 단일·복수 선택을 확인했다. GitLab 접근이 이미 있는 계정으로 시험했으므로 새 계정의 초대 메일 수락 과정은 별도 확인이 필요하다.

## 주요 기능
- **대화형 기획** — 한 번에 하나씩, 선택지 2~4개로 묻는다. Claude는 `AskUserQuestion`, Codex는 단일 질문 도구와 복수 체크박스 화면을 쓴다. 둘 다 사용할 수 없을 때만 번호형으로 묻는다. 요청에서 알 수 있거나 AI가 정할 수 있는 값은 묻지 않는다.
- **HTML 화면 미리보기** — 기능 예시와 디자인 시안 A·B·C를 HTML 한 장으로 만들어 같은 파일만 갱신한다(샘플 수치). A/B/C·모두 보기로 비교하며 디자인 확정은 대화에서 받는다. Claude Desktop은 앱 안 Preview, Codex 앱은 앱 내 브라우저에 띄우고, 열 수 없으면 링크나 파일 위치를 안내한다.
- **자료 질문 두 개** — AI가 요청을 보고 쓸 자료를 짐작해 맞는지 확인하고, 앱에서 입력하거나 올릴 것이 있는지만 묻는다. 기간·반영 주기·실적 기준·이용 범위 같은 나머지는 AI가 정하고 확정 요약표에 '자동'으로 표시한다. 회사 자료 이용 범위와 앱 공개 범위는 항상 사내 전체다.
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

기획 로직(질문 순서·문구·선택지, 자료 질문, PLAN, 승인·생성 규칙)은 하나다. `skills/gscode-plan/references/clients.md`에서 현재 호스트의 `clients/claude.md` 또는 `clients/codex.md`만 선택해 질문·미리보기·연결 복구·개발 인계를 처리한다. Claude는 기존 질문 UI·MCP 인증·개발 인계를 유지하고 Codex 전용 선택 화면·시작 도우미를 읽거나 실행하지 않는다. 배포 스킬도 같은 방식으로 도구별 질문 어댑터를 분리한다.

| | Claude Code / Desktop | Codex 앱 (기본 모드) | Codex Plan 모드 | Codex CLI |
| --- | --- | --- | --- | --- |
| 질문 | AskUserQuestion | 사용 가능한 `request_user_input_async`, 없으면 번호형 | 비동기 도구 우선, 허용된 `request_user_input` 또는 번호형 | 실제 사용 가능한 도구, 없으면 번호형 |
| 답하기 | 단일·복수 선택 또는 직접 입력 | 단일은 짧은 질문과 버튼, 복수는 한 화면의 체크박스로 고른 뒤 한 번 완료 | 실제 단일·복수 지원에 맞춤 | Windows 복수는 선택 화면, 사용할 수 없으면 번호·라벨·직접 입력 |
| 미리보기 | 앱 안 Preview, 같은 탭 갱신 | 앱 내 브라우저 탭 하나를 다시 불러옴 (안 되면 링크) | 왼쪽과 같음 | 파일 위치 한 줄 안내 |

HTML 미리보기는 Windows PowerShell 스크립트로 시스템 임시 폴더에 만들고, 기획이 끝나면 지운다. PowerShell이 없는 환경(macOS·Linux)에서는 미리보기 없이 글로 설명한다.

질문 흐름의 `multiSelect`·`exclusive`는 모든 클라이언트에 공통이다. 비동기 질문은 실제 답변이 도착하기 전까지 미확정이며 추천·사전 선택·표시 완료를 승인으로 기록하지 않는다. 단일 질문에 여러 번호가 오거나 배타 항목을 함께 고르면 그 질문만 확인한다. 실제 앱에 여러 화면을 요청한 디자인 직접 입력은 별도 규칙대로 반영한다.

0.4.6의 Codex 복수 선택은 `scripts/selection-ui.ps1`의 임시 로컬 화면에서 여러 체크를 유지하고 한 번 완료한다. 단일은 기존 질문 도구 또는 같은 화면의 라디오로 한 개만 받는다. 화면은 `deployment/frontend/src/planning-selector/`의 Vue 3·GSC X(`x-` 컴포넌트, ADR 0038) 원본을 `npm run build:planning-selector`로 플러그인 자원에 빌드한다. 자원 변경 시 빌드 결과도 함께 갱신한다. `SelectionForm.spec.ts`가 체크박스·라디오·완료 시 한 번 제출을, `node --test development-guardrail/tests/gscode-plan/test_selection_ui.mjs`가 실제 HTTP 화면·단일/복수·배타·취소·세션 경계를 확인한다. 0.4.7은 공통 컴포넌트 스타일도 명시적으로 빌드에 포함하고, `SelectionBundle.spec.ts`로 배포 CSS와 배포 JS의 카드 클릭·기존 체크·복수 저장을 검증한다. 시작 결과의 `sessionRoot`를 후속 호출에 넘겨 샌드박스의 TEMP가 달라도 같은 결과를 읽는다. 실제 AI의 화면 열기·완료 대기는 수동 확인 대상이다.

0.4.8 회귀 검증은 Windows PowerShell의 실제 HTTP 응답에서 `exclusive=[]`를 확인하고, 이전 버전의 `null`·빈 객체 응답으로도 배포 JS가 클릭·복수 저장을 처리하는지 검사한다. Chrome 확장으로 실제 브라우저에서 기능 세 개 동시 체크·완료, 디자인 단일 선택 전환, 입력/업로드 복수 선택·배타 해제를 실행한 뒤 `Wait`가 같은 선택 배열을 반환하는 것까지 확인했다(2026-10-26). 이 검증은 별도 테스트 세션이며 사용자의 실제 기획 답변으로 기록하지 않는다.

Windows 시작 도우미 0.4.3은 대화에 GSCode 도구가 노출되지 않을 때 같은 OAuth·MCP를 공식 app-server로 호출할 수 있다(`references/launcher.md`). 규칙 조회와 생성 승인 조건을 그대로 적용하며 새 AI 대화를 실행하지 않는다.

## 알려진 제약
- 기획 스킬은 `gscode.yaml`을 쓰지 않는다. 앱이 쓰는 회사 데이터는 개발 중인 AI가 회사 규칙 G-02에 따라 `data`에 선언하고, 데이터 사용 승인의 원본은 플랫폼에 등록된 앱 데이터(`get_project`의 `dataSources`)다(10.27, S15P31A406-268).
- 자료 승인 상태값과 "미승인 자료를 샘플 자료로 대신해 개발" 정책이 정해지지 않았다.
- 생성 승인은 Skill 동작 규칙이며 서버가 검증할 수 있는 승인 기록은 없다.


0.5.3은 Codex 샌드박스에서 파일 쓰기는 되지만 이름 변경이 거절되는 경우를 처리한다. 선택 상태·답변은 파일 이름 변경 없이 배타 파일 잠금으로 기록하고 읽기와 경합하면 최대 2초 재시도한다. `test_selection_ui.mjs`는 임시 폴더의 이름 변경·삭제를 실제 ACL로 거절한 상태에서 네 항목 동시 선택과 완료 저장을 검증하고 테스트 후 ACL을 복원한다. 권한 오류를 선택 도구 없음으로 간주해 번호 입력으로 자동 전환하지 않는다. Claude의 질문 어댑터·질문 정의는 변경하지 않는다.

## 기획·개발 확인 흐름 (S15P31A406-301)

기획 초안과 데이터·보안 주의사항을 한 번 확인받아 생성하고, 생성 후 디자인 시안 승인 → 자율 구현·검사 → 확인용 배포 승인·요청 → 화면 검토 → 공개 요청 승인 순서로 진행합니다. HTTP 미리보기는 정상 응답을 확인한 뒤 열고 실패 시 기존 탭에서 재시도합니다.

시안(`dynamic-preview.ps1`, 호환용 `preview.ps1`)은 GSC X 디자인 기준(ADR 0038)을 흉내 낸 정적 HTML입니다. `<html data-color-theme="jade-green">`, 회색 페이지 배경 위 흰 카드, 조회 조건·"총 N" 버튼 바·표·x-form 모양을 `--x-*` 변수로만 그리고, 상단 내비게이션 바·사이드 메뉴·헤더 없이 서비스 본문만 보여 줍니다. `assets/preview-theme.css`는 `deployment/frontend/src/components/x/styles/tokens.css`의 `:root`와 `[data-color-theme='jade-green']` 블록을 그대로 담습니다.

Windows에서는 node --test development-guardrail/tests/gscode-plan/test_dynamic_preview.mjs로 동적 시안·동일 파일 갱신·입력 이스케이프·정리 범위와 디자인 토큰 일치를 검사합니다. 토큰 검사는 `preview-theme.css`와 시안 HTML의 `<style>`이 원본 `tokens.css`와 같은 두 블록을 갖는지, 두 템플릿(`frontend`, `fullstack`)의 `frontend/src/components/x/styles/tokens.css`가 원본과 같고 `src/assets/main.css`가 `../components/x/styles/index.css`를 불러오는지, 시안에 `nav`·`aside`·`header` 요소가 없는지 확인합니다. `test_preview.mjs`도 호환용 시안에 같은 토큰과 본문 전용 구성이 들어가는지 확인합니다.
