# GSCode Planning UI 인터페이스 계약 (UX MVP / PROVISIONAL)

## 1. 목적
Claude Desktop Code와 Codex Desktop은 **같은 기능·문구·검증 규칙·기획 결과**를 제공한다. 화면 디자인과 렌더러는 달라도 된다. 이 계약은 Skill 동작 명세이며 **현재 MCP 서버가 UI를 제공한다는 의미는 아니다**.

## 2. 단계
1. `similar_apps`: 유사 앱 미리보기(실제 앱 URL이 있을 때에만), 사용/새로 만들기/확인 후 결정/확장 문의.
2. `features`: 실제 UI 컴포넌트 축소 미리보기가 있는 선택형 기능 카드. 추천 기능은 표시하며 해제 가능.
3. `preview`: 선택 기능 조합 전체 HTML 프리뷰. 가짜 샘플 데이터와 변경 요청 표시.
4. `data_and_permissions`: 사내 데이터/공공 API/Excel·CSV/없음, 조회/수정 필요, 요청한 조회 범위. 권한이 아닌 요청임을 명시.
5. `review`: 주요 설정과 보안 주의사항을 짧게 확인. 필수 항목 미확정 시 생성 차단.
6. `create`: 이름/쉬운 기술 설명/허용 visibility/최종 기획을 승인한 후만 `create_project`.

## 3. 필드와 검증
| 필드 | 타입 | 출처 | 필수조건 |
| --- | --- | --- | --- |
| `similar_app_decision` | `reuse / new / review / extend / none` | 사용자 | 유사 앱 검색 결과가 있을 때 분기 선택 필수. `review`는 결정 완료 아님 |
| `features` | 기능 ID 목록 | 사용자(추천 기본값) | 1개 이상 |
| `preview_reviewed` | boolean | 사용자 응답 | 기능·디자인 승인 필요(실제 응답 없이 자동 true 금지) |
| `preview_change_request` | string? | 사용자 | 기타 변경 요청이 있으면 변경 반영 후 재확인 |
| `data_sources_requested` | 사내/외부 API/파일/없음 목록 | 사용자 | 데이터 필요 여부 파악 |
| `file_usage` | planning_only / runtime_upload? | 사용자 | 파일 선택 시 구분 |
| `data_operation` | read_only / write_requested | 사용자 | 필수, 실제 사용 권한과 별개 |
| `data_scope_requested` | self / own_department / all_departments / designated_users / undecided | 사용자 | 필수 선택, `undecided`는 미확정으로 유지. `self`·`designated_users`는 대화형 경로(9절)만 사용하고 7절 로컬 브라우저 화면은 기존 3개 값만 받는다 |
| 자료 세부 필드 | 9절 표 | 사용자·요청·답에서 추론 | 고른 자료에 해당할 때만, 요청 범위이며 실제 권한 아님 |
| `data_lookup` | found / none / forbidden / unavailable | `search_data_sources` 결과 | 네 상태를 구분해 기록. `none`·`unavailable`을 '회사에 자료 없음'으로 해석 금지 |
| `data_connection` | not_needed / approved / deferred_sample / unconfirmed | AI 판단+플랫폼 정책 | 실제 자료 연결 계획. 프로젝트 생성 승인과 별개 |
| `policy_acknowledged` | boolean | 사용자 | 필수 정책 설명 확인(정책 준수 보증 아님) |
| `project_type` | frontend / fullstack | AI 제안+정책 | 사용자에게 기술값 직접 선택 요구하지 않음 |
| `visibility` | 서버 허용값 | 중앙 플랫폼+사용자 확인 | 미확정이면 생성 금지 |
| `template_id` | 승인된 식별자 | 중앙 플랫폼 | 미확정이면 생성 금지 |
| `creation_approved` | boolean | 사용자 명시 승인 | true 확인 전 create_project 금지; AI가 조작한 bool을 중앙 증명으로 취급 금지 |

## 4. 프리뷰 계약
- **기능 카드**: `title`, `summary`, `preview_kind`(line_chart/bar_chart/kpi/table/form 등), `recommended`, `selected`; 실제 UI에 가까운 축소 렌더링. 작은 일반 아이콘만 제공하는 것은 목표 미달.
- **전체 프리뷰**: 위 카드 선택 결과와 일치하는 화면 구성. 가능하면 HTML로 렌더링해 필터·탭 같은 기본 동작 지원. 샘플 데이터 표시 필수.
- **유사 앱 카드**: MCP에 실제 `app_url`이 있다면 링크 제공. 이미지/스크린샷은 **실제로 접근·확인된 것만** 실제 앱 프리뷰로 표시. 없으면 '실제 화면 미제공' 명시.
- UI 미지원 클라이언트에서는 호스트 선택형 질문 또는 명확한 텍스트 선택지로 대체. UI 제공을 허위로 보고하지 않음.

## 5. 중앙 플랫폼 협의 (현재 OPEN)
- Claude/Codex 양쪽에서의 인터랙티브 HTML 프리뷰 표시 방법 (MCP Apps/별도 로컬 웹 프리뷰 등 실증 후 확정)
- `visibility` 허용값, 템플릿 조회·결정 경로, 데이터 승인의 실제 절차
- 검증 가능한 생성 승인 기록과 서버 측 승인 게이트
- 유사 앱의 실제 화면/URL 제공 경로 및 기존 앱 확장 요청 흐름
- 프리뷰의 코드 생성·저장·수명주기·격리 정책

## 6. 로컬 HTML 프로토타입 구현 (V3)
- `planning-ui/index.html`: 의존성 없는 로컬 HTML 프리뷰, 기능 선택 카드, 필터 인터랙션, 필수 결정 게이트, PLAN.md 및 JSON 파일 내보내기.
- 이 프리뷰는 **실제 사내 유사 앱 화면이 아니며**, Mock 텍스트만 보여준다.
- `designChoice=custom`이면 프리뷰를 자동 변경하지 않고 다음 진행을 차단한다. Agent가 변경 내용을 반영한 신규 프리뷰를 만들어 재승인받아야 한다.
- 본 화면에는 MCP 연결이나 생성 API가 없다. 확인 체크는 중앙 플랫폼 승인 기록이 아니다.
- Claude/Codex 연동 전에는 로컬 브라우저에서 파일을 여는 별도 UX 실험 수단이다.

## 7. 로컬 브라우저 기획 세션 (V5 local MVP, Mock 전용)
MCP Apps 인라인 렌더링을 지원하지 않는 클라이언트(Claude Desktop Code, Codex Desktop)를 위한 경로. 구현: `mock/planning-local-server.mjs`(HTTP 처리), `mock/planning-daemon.mjs`(분리 실행되는 로컬 웹 서버 프로세스), `mock/planning-control.mjs`(재사용·시작·종료), `mock/planning-store.mjs`(파일 세션 저장소), `mock/planning-decisions.mjs`, `planning-ui/local-bridge.js`, MCP 등록: `mock/apps-sdk-server.mjs`. 기존 MCP Apps 경로(`ui://gscode/planning/index.html`, `submit_planning_decisions`)는 그대로 유지한다.

### 도구
| 도구 | 입력 | 출력 |
| --- | --- | --- |
| `open_planning_ui` | 없음 | `session_id`, `url`(`http://127.0.0.1:<port>/s/<session_id>/#token=<token>`), `expires_at`, `browser_open_attempted`, `server_reused`, `project_created:false` |
| `get_planning_result` | `session_id` | `status`: `pending` / `completed` / `expired` / `not_found`, `completed`이면 `decisions`, `submitted_at`; 항상 `project_created:false` |

### decisions (서버 재검증)
`selected_features`(trend/departments/kpi/table, 1개 이상·중복 금지), `similar_app_decision`(=`new`만 허용), `similar_reviewed`=true, `preview_confirmed`=true, `design_choice`(=`recommend`만 허용; `custom`은 프리뷰 재생성 필요로 거부), `design_notes`(≤1000자), `data_kind`, `file_usage`, `data_operation`, `requested_scope`(`undecided` 거부), `project_name`(1~100자 한 줄), `policy_confirmed`=true, `plan_review_confirmed`=true, `mock`=true. 정의되지 않은 키는 거부한다.

### HTTP (브라우저 ↔ 로컬 서버)
- `GET /s/<id>/`: 기존 `planning-ui/index.html`을 제공하고 `mcp-bridge.js`만 `local-bridge.js`로 교체. CSP nonce 적용.
- `GET /api/sessions/<id>/status`, `POST /api/sessions/<id>/submit`: `Authorization: Bearer <token>` 필수. 제출은 `Origin` 일치, `Content-Type: application/json`, 본문 16KB 이하. 중복 제출은 `409 ALREADY_SUBMITTED`(최초 결과 유지), 검증 실패는 `422 VALIDATION_ERROR` + 필드별 `errors`.

### 보안·수명주기
- `127.0.0.1`에만 바인딩, 루프백 이외 원격 주소 거부, `Host` 헤더 검증(DNS rebinding 차단), CORS 헤더 미발급·`OPTIONS` 거부, 교차 출처 `Origin`/`Sec-Fetch-Site` 거부.
- `session_id`(128bit)와 토큰(256bit)은 `crypto.randomBytes`로 요청마다 발급. 서버는 토큰의 SHA-256만 보관하고 상수 시간 비교한다. 토큰은 URL 프래그먼트로만 전달돼 서버 로그·Referer에 남지 않으며, 페이지가 로드되면 주소창에서 제거된다(`Referrer-Policy: no-referrer`).
- **프로세스 분리:** 로컬 웹 서버는 MCP stdio 서버와 별도인 데몬 프로세스(`planning-daemon.mjs`)로 실행된다. MCP 서버는 detached(별도 프로세스 그룹, 콘솔·stdio 없음, `unref`)로 데몬을 띄우므로, 호스트가 MCP 연결을 닫거나 MCP 프로세스를 종료해도(Windows의 Node 호스트 job object 종료 포함) 브라우저 화면은 유지된다. MCP 프로세스 종료 시에는 데몬과 세션 파일을 건드리지 않는다.
- **세션 저장:** 세션은 사용자 전용 상태 디렉터리(`GSCODE_PLANNING_STATE_DIR`, 기본 Windows `%LOCALAPPDATA%\gscode-planning`, 그 외 임시 디렉터리 아래 `gscode-planning-<uid>`)의 `sessions/<session_id>.json`에 세션별로 저장된다. 임시 파일(배타 생성, 0600) 작성 후 rename으로 원자적으로 교체하며, 디렉터리는 0700·심볼릭 링크 거부. 토큰 원문은 저장하지 않고 SHA-256만 저장한다.
- **보존 정책:** 미제출 세션은 생성 후 30분(`GSCODE_PLANNING_TTL_MS`), 제출된 결과는 제출 후 60분(`GSCODE_PLANNING_RESULT_TTL_MS`) 보관된다. 만료되면 토큰 해시·선택값을 지운 tombstone(`expired` 응답용)으로 바뀌고 24시간(`GSCODE_PLANNING_TOMBSTONE_MS`) 뒤 삭제된다. 동시 활성 세션은 50개로 제한한다.
- **재사용·중복 방지:** 데몬은 `server.lock`(배타 생성)과 `server.json`(pid, port, 임의 `instance_id`, 관리 토큰)으로 식별한다. `open_planning_ui`는 `GET /healthz`로 `instance_id`·pid가 일치하는 실행 중 데몬을 재사용하고(`server_reused`), 없을 때만 새로 띄운다. 이미 건강한 데몬이 있으면 새 데몬은 즉시 종료한다.
- **유휴 종료:** 미제출 세션이 하나라도 있으면 유지되고(세션 TTL로 상한), 없으면 마지막 요청 후 10분(`GSCODE_PLANNING_IDLE_MS`) 뒤 스스로 종료한다. 제출 자체가 요청이므로 제출 직후에도 최소 유휴 시간만큼 유지되며, 결과는 데몬과 무관하게 파일에서 조회된다.
- **종료 명령:** `node mock/planning-control.mjs stop`(`npm run planning:stop`)은 `/healthz`로 신원을 확인한 뒤 관리 토큰으로 `POST /admin/shutdown`을 호출한다. pid에 시그널을 보내지 않으므로 다른 Node.js 프로세스를 종료하지 않는다. 응답하지 않는 경우 오래된 상태 파일만 정리한다. `/healthz`·`/admin/*`는 `Origin`/`Sec-Fetch-*` 헤더가 있는 브라우저 요청을 거부한다.
- `get_planning_result`는 MCP stdio 연결을 통해서만 호출되며, 새 MCP 프로세스에서도 같은 `session_id`로 저장소의 결과를 조회한다(데몬이 꺼져 있어도 가능, 토큰을 Agent 대화에 다시 넘기지 않음). 데몬이 재시작되면 포트가 바뀔 수 있으므로 이전 링크 대신 새 `open_planning_ui` 링크를 사용한다.
- 진단 로그(`.gscode-debug/mcp-apps.log`)에는 세션 ID 등 요약만 남기며, 토큰·관리 토큰·`#token=`·`Bearer` 값은 기록 직전에 다시 마스킹한다.
- 브라우저 자동 열기는 Windows/macOS 및 DISPLAY가 있는 Linux에서만 시도한다(`GSCODE_PLANNING_OPEN_BROWSER=0`으로 비활성화). 실제 창 표시 여부는 확인할 수 없으므로 링크를 항상 함께 제공한다.

### 하지 않는 것
- 7절 경로는 V6부터 **선택적 대체 경로**다. 기본 경로는 8절의 대화형 기획이다.
- 제출은 `create_project` 승인이 아니다. 서버는 어떤 생성 API도 호출하지 않는다.
- 제출 후 Agent 대화가 자동으로 재개되지 않는다. 사용자가 '선택 완료'라고 말하면 Agent가 `get_planning_result`를 호출한다.
- 실제 GSCode, GitLab, RDS, SSO 연결 없음.

## 8. 대화형 기본 경로 (V6)
Claude Desktop Code에서 별도 브라우저 없이 기획을 끝내는 기본 경로. 구현: `skills/gscode-plan/SKILL.md`, 질문 정의 `skills/gscode-plan/references/question-flow.json`, 응답 형식 `skills/gscode-plan/references/response-style.md`, 화면 미리보기 `skills/gscode-plan/scripts/preview.ps1` + `assets/preview-template.html` + `assets/preview-default.json`, Mock 검증 드라이버 `mock/plan-conversation.mjs`.

- 질문은 AskUserQuestion으로 한 번에 하나(선택지 2~4개, 필요 시 복수 선택·직접 입력). 3절 필드에 그대로 기록한다: `similar_app_decision`, `features`, `design_choice`(`one-screen`/`tabs`/`analysis`), `preview_change_request`, `data_sources_requested`(`internal`/`file`/`public_api`/`none`), `file_usage`, `data_operation`, `data_scope_requested`, `project_display_name`(한국어 허용), `plan_confirmed`, `visibility`, `creation_approved`.
- `preview_reviewed`는 디자인 질문에 실제로 답했을 때만 참으로 본다. AskUserQuestion의 `preview` 필드는 Desktop 표시가 확인되지 않아 쓰지 않는다.
- 기능 예시와 디자인 시안은 HTML 템플릿 하나로 만든 샘플 데이터 페이지 **한 장**(`gscode-preview-*/preview.html`, 시스템 임시 폴더)으로 보여 준다. 처음 한 번 만들고 이후에는 같은 파일의 작은 기획 설정(단계·기능·디자인·변경 요청)만 갱신한다. 기획이 끝나면 정리한다.
- 표시: 호스트의 내장 미리보기(Claude Desktop Code의 Browser pane)에 file URL로 열고, 갱신 뒤 같은 URL로 다시 불러온다. Desktop은 프로젝트 폴더 밖 파일을 정적 스냅샷으로 보여 주므로 페이지는 스크립트 없이 완성된 화면이다. 자동으로 열 수 없으면 '화면 미리보기를 클릭해 디자인을 확인해주세요.'와 `[화면 미리보기](file URL)` 링크만 준다. 도구 성공 응답은 사용자 화면 표시 확인이 아니다.
- 미리보기 화면은 질문·선택 컨트롤이 없다. 선택은 채팅의 AskUserQuestion에서만 받는다.
- 기획 초안은 기존 `PLAN.md`를 덮어쓰지 않는다. 있으면 `PLAN.draft.md`(`-2`, `-3`…)에 쓴다.
- `project_type`, `template_id`, 정책 버전, 저장소 식별자는 묻지 않는다(AI 판단 또는 플랫폼 위임).
- `plan_confirmed=confirmed`는 PLAN.md 초안 작성까지만 허용한다. `visibility`·`creation_approved` 질문은 SKILL.md 7절의 생성 조건이 모두 충족됐을 때 별도 메시지로만 묻는다.

## 9. 자료 질문 구체화 (V7)
대화형 경로의 자료 단계는 자료 종류에서 끝내지 않고, 고른 자료에 따라 개발에 필요한 것만 이어서 묻는다. 정의: `skills/gscode-plan/references/question-flow.json`(`when`, `implies`, `other`), 검증: `mock/plan-conversation.mjs`, `tests/test_conversational_plan.py`.

| 필드 | 값 | 묻는 조건 |
| --- | --- | --- |
| `data_subject` | sales / contracts / targets / customers / other | 회사 내부 자료 또는 파일 |
| `sales_basis` | recognized / contracted / paid / undecided | 회사 자료 또는 파일 + 업무 자료가 매출·계약 |
| `metrics` | amount / achievement / count / growth / other | 회사 내부 자료 또는 파일 |
| `target_source` | company / file / app_input | 달성률을 고르고 목표 자료가 없을 때. `implies`로 자료 종류·수정 여부를 함께 기록 |
| `breakdown` | department / team / person | 부서별 비교 기능 + 회사 자료 또는 파일 |
| `file_usage` | planning_only / runtime_upload / periodic_refresh | 파일 |
| `file_uploader` | self / department_staff / anyone | 앱에서 파일을 올릴 때 |
| `source_roles` | fill_gap / replace / compare | 회사 자료 + 앱에서 올리는 파일 |
| `public_subject` | economy / market / weather / public_stats / other | 외부 공개 자료 |
| `public_source` | recommend / undecided / specified(+`public_source_note`) | 외부 공개 자료 |
| `public_link` | overlay / side / calc | 외부 공개 자료 + 회사 자료 또는 파일 |
| `period` | this_year / last_12_months / last_3_years / all | 실제로 연결하는 자료가 있을 때 |
| `refresh` | daily / monthly / realtime / undecided | 회사·외부 자료, 주기적 파일 |
| `edit_target` | targets / corrections / notes / new_records / other | 수정 필요 |
| `edit_who` | self / department_staff / admins / anyone | 수정 필요 |
| `scope_designated` | managers / executives / sales_ops / other | 이용 범위가 지정된 사람 |

- 요청에서 분명히 알 수 있는 값은 질문 전에 기록하고(출처: 요청에서 확인) 묻지 않는다. 선택지의 `implies` 값도 묻지 않는다(출처: 답에서 추론).
- `search_data_sources`는 회사 내부 자료가 선택되면 한 번 호출한다. 결과는 `data_lookup` 네 상태로 기록하고, `access_status`·`allowed_operations`는 그대로 보존한다.
- `data_connection`: 승인 확인 시 `approved`, 미승인이지만 플랫폼 정책이 샘플 자료 개발을 허용하면 `deferred_sample`, 둘 다 확인되지 않으면 `unconfirmed`. `unconfirmed`이면 생성 가능 여부를 확정하지 않는다(생성 불가로 단정하지도 않는다).
- 생성 조건은 `contracts/mcp-tools.md` 3.5의 필수 입력과 플랫폼 정책에서만 온다. 자료 승인 자체는 `create_project` 입력이 아니다.
