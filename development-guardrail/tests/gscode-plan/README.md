# GSCode 기획 Skill (`gscode-plan`) — MVP

비개발 사내 직원이 Claude Code·Codex 대화 안에서 **요청에 맞춘 기획 초안을 먼저 검토**하고, 동의한 기획으로 앱 만들기를 시작하도록 돕는 Skill이다.

## 검증 범위

- **기획:** 사용자 원문에서 목적·제약·동의 범위를 먼저 적고, 대화가 이를 벗어났는지 확인합니다. [공통 대화 검토](tests/agent-planning-ux.md#대화-전에-사용자-원문에서-기준-정하기)와 [사전 기준·대조 사례](tests/planning-conversation-cases.json)를 사용합니다. AI가 만든 PLAN·선택지·시안 JSON을 요구 해석의 정답으로 삼지 않습니다.
- **올리기 전:** 배포 스킬의 [기존 로컬 코드 검사](../../plugins/gscode/skills/gscode-deploy/references/local-check.md)를 실행합니다. 앱마다 별도 JSON 평가나 새로운 테스트 단계를 추가하지 않습니다.
- **확인용 배포:** 실제 저장소 코드를 올려 배포 플랫폼 CI/CD에서 실행한 규칙 검사·빌드·테스트 결과를 확인합니다. 도구 테스트·로컬 결과는 이 실행을 대체하지 않습니다. 필요한 화면 검토도 실제로 확인한 범위만 기록합니다.

아래 선택 화면·시안 자동 테스트는 지원 도구를 고칠 때 사용하는 회귀 검사입니다. 앱별 JSON 옵션은 입력 전달·렌더링 문제를 확인하는 선택 기능이며 **요구 해석이 맞는지 자동으로 채점하는 기능이 아닙니다.** 기획 검토 기록과 로컬 검사·플랫폼 CI/CD 결과를 별도로 남깁니다.

> **현재 상태:** 실제 배포 플랫폼 MCP 계약(`contracts/mcp-tools.md`)에 맞췄고, GSCode 플러그인에 등록된 플랫폼 MCP 서버에 바로 연결해 쓴다. 로컬 플랫폼과 Codex 앱에서 규칙·템플릿 조회, 기획 확정·프로젝트 생성, 사용자 Git 접근 확인, 개발 폴더 인계와 단일·복수 선택을 확인했다. GitLab 접근이 이미 있는 계정으로 시험했으므로 새 계정의 초대 메일 수락 과정은 별도 확인이 필요하다.

## 주요 기능
- **대화형 기획** — 요청으로 초안을 먼저 제안하고 생성 동의를 한 번 받는다. 사용자가 특정 항목을 직접 고르기를 요청했을 때만 현재 클라이언트의 단일·복수 선택 도구나 대체 절차를 사용한다. 기능·자료·이름 설문을 기본 단계로 추가하지 않는다.
- **HTML 화면 미리보기** — 앱별 기능 추천을 `uiType`으로 변환해 폼·목록·상세·승인·차트·카드·표를 한 HTML에 샘플로 표시한다. 추천 시안 확인·수정·다른 시안 보기는 같은 파일을 갱신하고, 디자인 확정은 대화에서 받는다. Claude Desktop은 앱 안 Preview, Codex 앱은 앱 내 브라우저에 띄우고, 열 수 없으면 링크나 파일 위치를 안내한다.
- **자료와 공개 범위 구분** — 기본 기획은 요청으로 초안을 작성하고 추정·미확인을 표시한다. 자료·입력 방식 선택은 사용자가 따로 요청한 경우의 호환 기능이다. 자료 이용 권한은 실제 승인으로 확인하고, 앱 공개 범위는 확인용 화면 검토 후 사내 전체·부서·사용자 중 사용자가 지정한다. 이미 지정한 대상이나 같은 범위의 승인은 반복해서 묻지 않는다.
- **확정과 생성 승인을 한 번에** — "확정하고 프로젝트를 만들까요?"에서 `이대로 만들기`를 고르면 PLAN 초안을 쓰고 바로 `create_project`로 생성을 **요청**한다. 기존 `PLAN.md`는 덮어쓰지 않고 `PLAN.draft.md`(`-2`, `-3`…)로 저장한다. GitLab 저장소를 직접 만들지 않는다.
- **생성 뒤 개발 연결** — 개발 요청을 받으면 실제 프로젝트 저장소와 현재 폴더를 대조해 이미 열린 프로젝트에서 시안 확인으로 이어간다. 아직 열지 않았다면 실제 Git 접근을 확인하고 필요한 다운로드·기획서 전달·클라이언트 열기를 진행한다. 초대 수락 안내는 필요한 경우에만 하며, 포털의 개발 이어가기 버튼을 다시 누르게 하지 않는다. 포털 안내는 나중에 다시 열거나 직접 진행할 수 없을 때 제공한다.
- **직접 입력** — 모든 질문에서 선택지 밖의 내용을 입력할 수 있고, 입력한 글 그대로 기획서에 기록한다. 직접 입력한 기능은 화면 미리보기에도 나타난다.
- **생성 요청 검증 처리** — 입력값 검증에서 거절되면 문제 항목만 보완한다. 기술 문제는 플랫폼 규칙대로 고치고, 업무 선택(이름)만 묻는다. 승인 범위를 벗어나면 다시 승인받는다.

## 구성
| 경로 (저장소 기준) | 내용 |
| --- | --- |
| `development-guardrail/plugins/gscode/skills/gscode-plan/` | Skill 원본: `SKILL.md`, `references/`(질문 흐름·응답 형식·생성 검증 규칙·클라이언트별 표시), `scripts/dynamic-preview.ps1`, `assets/`, `agents/openai.yaml`(Codex 표시 정보) |
| `development-guardrail/tests/gscode-plan/contracts/` | 실제 배포 플랫폼 MCP 계약(`mcp-tools.md`)과 기획 필드 계약(`planning-ui.md`) |
| `development-guardrail/tests/gscode-plan/docs/userflow.html` | 앱 기획부터 시안·기능 확인, 공개 범위 선택과 승인 후 사용까지의 현재 공통 흐름 |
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

질문 흐름의 `multiSelect`·`exclusive`는 모든 클라이언트에 공통이다. 비동기 질문은 실제 답변이 도착하기 전까지 미확정이며 추천·사전 선택·표시 완료를 승인으로 기록하지 않는다. 단일 질문에 여러 번호가 오거나 배타 항목을 함께 고르면 그 질문만 확인한다. 기능 선택지는 앱별로 2~4개를 동적으로 만들고, 실제 앱에 여러 화면을 요청한 디자인 직접 입력은 별도 규칙대로 반영한다.

0.4.6의 Codex 복수 선택은 `scripts/selection-ui.ps1`의 임시 로컬 화면에서 여러 체크를 유지하고 한 번 완료한다. 기능 질문은 요청마다 만든 `feature-options.json`을 `-OptionsPath`로 넘겨 2~4개의 기능·설명·`uiType`을 화면에 표시하며, 고정 대시보드 선택지는 두지 않는다. 단일은 기존 질문 도구 또는 같은 화면의 라디오로 한 개만 받는다. 화면은 `deployment/frontend/src/planning-selector/`의 Vue 3·GSC X(`x-` 컴포넌트, ADR 0038) 원본을 `npm run build:planning-selector`로 플러그인 자원에 빌드한다. 자원 변경 시 빌드 결과도 함께 갱신한다. `SelectionForm.spec.ts`가 체크박스·라디오·완료 시 한 번 제출을, `node --test development-guardrail/tests/gscode-plan/test_selection_ui.mjs`가 실제 HTTP 화면·동적 기능·단일/복수·배타·취소·세션 경계를 확인한다. 0.4.7은 공통 컴포넌트 스타일도 명시적으로 빌드에 포함하고, `SelectionBundle.spec.ts`로 배포 CSS와 배포 JS의 카드 클릭·기존 체크·복수 저장을 검증한다. 시작 결과의 `sessionRoot`를 후속 호출에 넘겨 샌드박스의 TEMP가 달라도 같은 결과를 읽는다. 실제 AI의 화면 열기·완료 대기는 수동 확인 대상이다.

0.4.8 회귀 검증은 Windows PowerShell의 실제 HTTP 응답에서 `exclusive=[]`를 확인하고, 이전 버전의 `null`·빈 객체 응답으로도 배포 JS가 클릭·복수 저장을 처리하는지 검사한다. Chrome 확장으로 실제 브라우저에서 기능 세 개 동시 체크·완료, 디자인 단일 선택 전환, 입력/업로드 복수 선택·배타 해제를 실행한 뒤 `Wait`가 같은 선택 배열을 반환하는 것까지 확인했다(2026-10-26). 이 검증은 별도 테스트 세션이며 사용자의 실제 기획 답변으로 기록하지 않는다. 동적 HTML 미리보기는 `test_dynamic_preview.mjs`에서 기능 유형별 렌더링·같은 파일 갱신·HTML 이스케이프·정리를 검사한다.

Windows 시작 도우미 0.4.3은 대화에 GSCode 도구가 노출되지 않을 때 같은 OAuth·MCP를 공식 app-server로 호출할 수 있다(`references/launcher.md`). 규칙 조회와 생성 승인 조건을 그대로 적용하며 새 AI 대화를 실행하지 않는다.

## 앱별 선택지로 자동 테스트하기

`test_selection_ui.mjs`는 앱 이름이나 업무별 기능을 고정하지 않고 선택 도구의 공통 계약을 확인합니다. 기본 입력은 선택지 2·3·4개, 지원하는 8가지 `uiType`, 서로 다른 ID 조합입니다. 선택·직접 입력 보존, 입력 교체 후 세션 분리, 단일·복수 선택, 배타 조건, 취소·잘못된 요청·파일 권한 조건을 확인합니다.

이번 앱에서 만든 UTF-8 선택지 JSON을 `GSCODE_SELECTION_TEST_SPEC`에 지정하면 **기본 검증을 유지하면서 해당 앱 입력에 대한 검증을 추가**합니다. `{ "options": [...] }` 형식의 `label`·`value`·`description`·`uiType`을 받거나, 시안 입력의 `{ "features": [...] }` 형식에서 `name`·`id`·`description`·`uiType`을 사용할 수 있습니다. 선택 화면 한 번의 계약에 맞는 2~4개 항목을 넣으며, 이는 앱 전체 기능 수를 제한하는 규칙이 아닙니다. 여러 조합은 파일을 바꿔 같은 테스트로 반복합니다. 회사 원본 자료나 비밀값은 테스트 입력으로 복사하지 않습니다.

Windows PowerShell에서 실행합니다. 기존 환경 변수 값은 실행 후 복원합니다.

```powershell
$selectionSpecBefore = $env:GSCODE_SELECTION_TEST_SPEC
try {
    $env:GSCODE_SELECTION_TEST_SPEC = (Resolve-Path '<이번 앱의 선택지 JSON 경로>').Path
    node --test development-guardrail/tests/gscode-plan/test_selection_ui.mjs
} finally {
    $env:GSCODE_SELECTION_TEST_SPEC = $selectionSpecBefore
}
```

지정 파일이 없거나 유효한 선택지 계약을 따르지 않으면 실패로 드러납니다. 특정 앱의 잘 작동하는 업무 기능까지 검사하는 테스트는 아닙니다. 실제 대화·버튼 조작·완성된 앱의 동작은 [공통 수동 체크리스트](tests/agent-planning-ux.md)에 이번 앱의 요청과 기대 결과를 넣어 확인합니다.

## 앱별 기능으로 시안 자동 테스트하기

`test_dynamic_preview.mjs`도 업무 이름 대신 기능 개수·화면 유형·배치를 바꿔 같은 검증을 실행합니다. 기본 사례는 8가지 `uiType`, 기능 하나만 있는 앱, 여러 기능이 섞인 앱과 `grid`·`stack`·`tabs` 배치입니다. 제목·기능명·설명·순서·개수가 입력과 같은지, 요청하지 않은 그래프나 카드가 생기지 않는지, 같은 파일을 갱신했을 때 이전 기능·배치가 남지 않는지 확인합니다. 입력 이스케이프·정리 범위·공통 디자인 토큰 검증도 유지합니다.

실제 앱의 시안 JSON을 `GSCODE_PREVIEW_TEST_SPEC`에 지정하면 기본 사례를 유지하면서 그 앱의 생성·갱신 검증을 추가합니다. 입력은 `title`, 선택적인 `layout`, 비어 있지 않은 `features` 배열이며 각 기능에는 `name`·`description`·`uiType`을 사용합니다. 기능 개수를 특정 앱의 개수로 고정하지 않습니다. 지원하지 않거나 없는 화면 유형을 일반 설명으로 표시하는 동작도 확인합니다. 원본 JSON은 읽기만 하고 테스트용 HTML과 갱신 입력은 임시 폴더에 만듭니다.

```powershell
$previewSpecBefore = $env:GSCODE_PREVIEW_TEST_SPEC
try {
    $env:GSCODE_PREVIEW_TEST_SPEC = (Resolve-Path '<이번 앱의 시안 JSON 경로>').Path
    node --test development-guardrail/tests/gscode-plan/test_dynamic_preview.mjs
} finally {
    $env:GSCODE_PREVIEW_TEST_SPEC = $previewSpecBefore
}
```

이 테스트는 생성한 HTML의 구조·내용과 스크립트 결과를 검사합니다. 실제 브라우저에서의 시각적 품질·버튼 조작이나 완성된 앱의 업무 기능 검증은 [수동 체크리스트](tests/agent-planning-ux.md)로 별도 확인합니다.

## 알려진 제약
- 기획 스킬은 `gscode.yaml`을 쓰지 않는다. 앱이 쓰는 회사 데이터는 개발 중인 AI가 회사 규칙 G-02에 따라 `data`에 선언하고, 데이터 사용 승인의 원본은 플랫폼에 등록된 앱 데이터(`get_project`의 `dataSources`)다(10.27, S15P31A406-268).
- 자료 승인 상태값과 "미승인 자료를 샘플 자료로 대신해 개발" 정책이 정해지지 않았다.
- 생성 승인은 Skill 동작 규칙이며 서버가 검증할 수 있는 승인 기록은 없다.


0.5.3은 Codex 샌드박스에서 파일 쓰기는 되지만 이름 변경이 거절되는 경우를 처리한다. 선택 상태·답변은 파일 이름 변경 없이 배타 파일 잠금으로 기록하고 읽기와 경합하면 최대 2초 재시도한다. `test_selection_ui.mjs`는 임시 폴더의 이름 변경·삭제를 실제 ACL로 거절한 상태에서 네 항목 동시 선택과 완료 저장을 검증하고 테스트 후 ACL을 복원한다. 권한 오류를 선택 도구 없음으로 간주해 번호 입력으로 자동 전환하지 않는다. Claude의 질문 어댑터·질문 정의는 변경하지 않는다.

## 기획·개발 확인 흐름 (S15P31A406-301)

기획 초안과 데이터·보안 주의사항을 한 번 확인받아 생성하고, 생성 후 디자인 시안 승인 → 자율 구현·검사 → 확인용 배포 승인·요청 → 화면 검토 → 공개 범위 선택 → 공개 요청 승인 순서로 진행합니다. HTTP 미리보기는 정상 응답을 확인한 뒤 열고 실패 시 기존 탭에서 재시도합니다.

시안(`dynamic-preview.ps1`, 호환용 `preview.ps1`)은 GSC X 디자인 기준(ADR 0038)을 흉내 낸 정적 HTML입니다. `<html data-color-theme="jade-green">`, 회색 페이지 배경 위 흰 카드, 조회 조건·"총 N" 버튼 바·표·x-form 모양을 `--x-*` 변수로만 그리고, 상단 내비게이션 바·사이드 메뉴·헤더 없이 서비스 본문만 보여 줍니다. `assets/preview-theme.css`는 `deployment/frontend/src/components/x/styles/tokens.css`의 `:root`와 `[data-color-theme='jade-green']` 블록을 그대로 담습니다.

Windows에서는 node --test development-guardrail/tests/gscode-plan/test_dynamic_preview.mjs로 동적 시안·동일 파일 갱신·입력 이스케이프·정리 범위와 디자인 토큰 일치를 검사합니다. 토큰 검사는 `preview-theme.css`와 시안 HTML의 `<style>`이 원본 `tokens.css`와 같은 두 블록을 갖는지, 두 템플릿(`frontend`, `fullstack`)의 `frontend/src/components/x/styles/tokens.css`가 원본과 같고 `src/assets/main.css`가 `../components/x/styles/index.css`를 불러오는지, 시안에 `nav`·`aside`·`header` 요소가 없는지 확인합니다. `test_preview.mjs`도 호환용 시안에 같은 토큰과 본문 전용 구성이 들어가는지 확인합니다.
