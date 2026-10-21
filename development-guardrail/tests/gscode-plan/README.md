# GSCode 기획 Skill (`gscode-plan`) — MVP

비개발 사내 직원이 Claude Desktop Code 대화 안에서 **선택만으로** 업무 앱·대시보드를 기획하고, 승인한 기획으로 GSCode 배포 플랫폼에 프로젝트 생성을 요청하도록 돕는 Skill이다.

> **현재 상태:** 실제 배포 플랫폼 MCP 연동은 **미완료**다. 유사 앱·자료·정책 조회, 프로젝트 생성과 입력값 검증은 모두 **Mock MCP 서버** 기반으로만 구현·검증했다. 계약은 `contracts/`에 PROVISIONAL로 정리돼 있다.

## 주요 기능
- **대화형 기획** — `AskUserQuestion`으로 한 번에 하나씩, 선택지 2~4개로 묻는다. 요청에서 이미 알 수 있는 내용은 다시 묻지 않는다.
- **HTML 화면 미리보기** — 기능 예시와 디자인 시안 A·B·C를 HTML 한 장으로 만들어 Claude Desktop의 Preview에 띄우고, 같은 파일만 갱신한다(샘플 수치).
- **조건부 자료 질문** — 회사 내부 자료 / 엑셀·CSV / 외부 공개 자료에 따라 필요한 것만 이어서 묻는다(실적 기준, 숫자, 기간, 반영 주기, 파일 사용 방식, 수정 대상·수정자, 이용 범위). 자료 목록 조회 결과(후보 있음 / 0건 / 권한 없음 / 조회 실패)를 구분해 기록한다.
- **PLAN 작성** — 기획 확정 시 `PLAN.md`를 쓰고, 기존 파일이 있으면 덮어쓰지 않고 `PLAN.draft.md`(`-2`, `-3`…)로 저장한다. 요청 범위와 실제 승인 상태를 나눠 적는다.
- **기획 확정 ≠ 생성 승인 ≠ 자료 접근 승인** — 기획 확정은 기획서 작성까지만 허용한다. 프로젝트 생성은 별도 질문에서 명시적으로 승인받은 뒤에만 `create_project`로 **요청**한다. GitLab 저장소를 직접 만들지 않는다.
- **생성 요청 검증 처리** — 입력값 검증에서 거절되면 문제 항목만 보완한다. 기술 문제는 플랫폼 규칙대로 고치고, 업무 선택(이름·공개 범위)만 묻는다. 승인 범위를 벗어나면 다시 승인받는다.

## 구성
| 경로 (저장소 기준) | 내용 |
| --- | --- |
| `development-guardrail/plugins/gscode/skills/gscode-plan/` | Skill 원본: `SKILL.md`, `references/`(질문 흐름·응답 형식·생성 검증 규칙), `scripts/preview.ps1`, `assets/` |
| `development-guardrail/tests/gscode-plan/contracts/` | Skill이 쓰는 MCP 도구 계약 초안, 기획 화면 계약, 생성 검증 확인 목록 — 모두 PROVISIONAL |
| `development-guardrail/tests/gscode-plan/mock/` | Mock MCP 서버(`server.mjs`), 대화형 기획 검증 드라이버(`plan-conversation.mjs`), 생성 검증 처리(`create-validation.mjs`), 선택 경로용 로컬 기획 화면·MCP Apps 서버 |
| `development-guardrail/tests/gscode-plan/planning-ui/` | 선택 경로(로컬 브라우저 기획 화면) 페이지 |
| `development-guardrail/tests/gscode-plan/tests/` | 자동 테스트(`test_*.py`)와 수동 검증 체크리스트(`agent-*.md`) |

이 README와 `contracts/`, `mock/`, `tests/` 안의 문서에 나오는 `skills/gscode-plan/…` 경로는 위 플러그인 안의 스킬 폴더를 뜻한다.

## Claude Desktop Code에서 사용
스킬은 GSCode 플러그인에 들어 있다. 저장소 루트에서 플러그인 마켓플레이스를 추가하고 설치한다([플러그인 안내](../../plugins/README.md)).

```bash
claude plugin marketplace add ./development-guardrail/plugins
```

```bash
claude plugin install gscode@gscode
```

새 세션에서 "영업 실적 대시보드를 만들고 싶어요"처럼 자연어로 요청하면 Skill이 선택된다. 실제 플랫폼 MCP 대신 Mock으로 시험하려면 Mock 서버를 따로 등록한다.

```bash
claude mcp add gscode-mock -- node "$(pwd)/development-guardrail/tests/gscode-plan/mock/server.mjs"
```

HTML 미리보기는 Windows PowerShell 스크립트로 시스템 임시 폴더에 만들고, 기획이 끝나면 지운다.

## Mock 서버와 테스트
필요 환경: Node.js 18+, Python 3. 미리보기 테스트는 Windows에서만 실행된다. 아래 명령은 이 폴더(`development-guardrail/tests/gscode-plan`)에서 실행한다.

```bash
npm ci                                        # MCP Apps 선택 경로용 의존성
python -m unittest discover -s tests -v       # 전체 자동 테스트
node mock/server.mjs                          # Mock MCP stdio 서버 단독 실행
```

Mock 시나리오는 환경 변수로 고른다: `GSCODE_SCENARIO`(유사 앱·정책·생성 상태), `GSCODE_DATA_SCENARIO`(자료 조회), `GSCODE_CREATE_SCENARIO`·`GSCODE_VALIDATION_SHAPE`(생성 입력 검증). 자세한 값은 `mock/server.mjs` 머리말 참고.

자동 테스트는 질문 흐름·문구·Mock 호출·생성 차단을 Mock 드라이버로 검증할 뿐, 실제 Claude 행동과 Desktop 화면 표시는 검증하지 않는다. 그 부분은 `tests/agent-planning-ux.md`로 직접 확인한다.

## 알려진 제약과 후속 연동
- 실제 GSCode MCP 서버·인증·중앙 플랫폼·GitLab·RDS와 연결하지 않았다. Mock 성공은 실제 연동 성공이 아니다.
- `create_project`의 `visibility` 허용값, `template_id` 조회 경로, 앱 유형 대응표, PLAN 크기 제한이 미확정이라 실제 환경에서는 생성 승인 단계까지 가지 않는다.
- 생성 입력 검증(Spring Validation) 오류 응답 형식이 계약 전이다. 후보 형식만 해석하고 그 밖은 멈춘다 — 확인 목록 `contracts/create-project-validation.md`.
- 자료 승인 상태값(`access_status`, `allowed_operations`)과 "미승인 자료를 샘플 자료로 대신해 개발" 정책이 정해지지 않았다.
- 생성 승인은 Skill 동작 규칙이며 서버가 검증할 수 있는 승인 기록은 없다.
- MCP 도구 이름이 팀 설계(`docs/wiki/02-architecture/guardrail-design.md`: `search_similar_projects`, `search_data_catalog`, `check_project_name`, `get_clone_info`)와 다르다(`search_similar_apps`, `search_data_sources` 등). 실제 API 확정 때 맞춰야 한다.
- 테스트가 Python(`unittest`)이다. 기술 스택 밖이라 계속 쓰려면 ADR이 필요하다.
- 플러그인 버전(`plugin.json`)은 올리지 않았다. 배포 묶음에 넣을 때 함께 올린다.
