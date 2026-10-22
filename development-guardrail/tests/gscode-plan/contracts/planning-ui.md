# GSCode 기획 필드 계약 (PROVISIONAL)

## 1. 목적
Claude Desktop Code에서 `gscode-plan` Skill이 대화로 기획할 때 묻는 단계, 기록하는 필드, 검증 규칙을 정한다. 이 계약은 Skill 동작 명세이며 **MCP 서버가 기획 UI를 제공한다는 의미는 아니다**. 구현: `skills/gscode-plan/SKILL.md`, 질문 정의 `skills/gscode-plan/references/question-flow.json`, 응답 형식 `skills/gscode-plan/references/response-style.md`, 화면 미리보기 `skills/gscode-plan/scripts/preview.ps1` + `assets/preview-template.html` + `assets/preview-default.json`.

## 2. 단계
1. `similar`: 유사 앱 조회. 결과가 있으면 사용/새로 만들기/확인 후 결정/확장 문의, 조회 장애면 다시 확인/계속.
2. `features`: 기능 선택(복수). 필요하면 화면 미리보기로 기능 예시를 먼저 보여 준다.
3. `design`: 고른 기능을 조합한 시안 A·B·C 중 선택. 변경 요청은 미리보기를 갱신한 뒤 디자인만 다시 묻는다.
4. `data`: 질문 두 개. 요청에서 짐작한 자료가 맞는지 확인하고, 앱에서 입력하거나 올릴 것을 묻는다. 나머지 자료 세부는 4절 규칙으로 자동으로 정한다.
5. `review`: 앱 이름을 정하고, 생성 조건이 갖춰졌으면 요약표와 함께 확정과 생성 승인을 한 질문으로 묻는다.
6. `create`: `이대로 만들기`면 PLAN 초안 작성 → `create_project` → 상태 1회 확인 → 사내 메일의 GitLab 초대 수락 안내.

## 3. 필드와 검증
| 필드 | 값 | 출처 | 필수조건 |
| --- | --- | --- | --- |
| `similar_app_decision` | `reuse / new / review / extend / none` | 사용자 | 유사 앱 검색 결과가 있을 때 분기 선택 필수. `review`는 결정 완료 아님 |
| `features` | `trend / departments / kpi / table` 목록 | 사용자(추천 기본값) | 1개 이상 |
| `design_choice` | `one-screen / tabs / analysis` | 사용자 | 필수 |
| `preview_change_request` | string? | 사용자 | 변경 요청이 있으면 미리보기 갱신 후 디자인 재확인 |
| `preview_reviewed` | boolean | 사용자 응답 | 디자인 질문에 실제로 답했을 때만 true |
| `data_sources_requested` | `internal / file / public_api / none` 목록 | AI 짐작 + 사용자 확인 | 필수. 직접 입력이면 다시 해석, 짐작할 수 없으면 자료 종류를 고르게 함 |
| `data_subject` | `sales / contracts / targets / customers / other` 목록 | AI 짐작 + 사용자 확인 | 회사 내부 자료 또는 파일일 때 |
| `public_subject` | `economy / market / weather / public_stats / other` 목록 | AI 짐작 + 사용자 확인 | 외부 공개 자료일 때 |
| `data_input` | `read_only / targets / corrections_notes / file_upload` 목록 | 사용자 | 자료가 있으면 필수. `read_only`는 다른 값과 함께 고르지 않음 |
| `data_operation` | `read_only / write_requested` | `data_input`에서 따라 나옴 | 실제 수정 권한과 별개 |
| `edit_target` | `targets / corrections / notes / other` 목록 | `data_input`에서 따라 나옴 | 입력·수정이 있을 때 |
| `file_usage` | `planning_only / runtime_upload` | `data_input`에서 따라 나옴 또는 자동 | `엑셀 파일 올리기`면 `runtime_upload`, 아니면 `planning_only` |
| `data_scope_requested` | `all_departments` | 고정 | 묻지 않음. 요청 범위이며 실제 권한 아님 |
| 자동 필드 | 4절 표 | AI(`autoDecide`) | PLAN에 값과 근거를 '자동'으로 기록, 확정 요약표에 '자동' 표시 |
| `data_lookup` | `found / none / forbidden / unavailable` | `search_data_sources` 결과 | 네 상태를 구분해 기록. `none`·`unavailable`을 '회사에 자료 없음'으로 해석 금지 |
| `data_connection` | `not_needed / approved / deferred_sample / unconfirmed` | AI 판단 + 플랫폼 정책 | 실제 자료 연결 계획. 프로젝트 생성 승인과 별개 |
| `project_display_name` | string(한국어 허용) | 사용자 | 필수 |
| `project_type` | `frontend / fullstack` | AI 제안 + 정책 | 사용자에게 기술값 선택을 요구하지 않음 |
| `plan_confirmed` | `approved / revise / save_only` | 사용자 | `approved`가 곧 생성 승인. `revise`면 `revise_target` 항목만 다시 묻음 |
| `creation_approved` | `approved / declined` | `plan_confirmed`에서 따라 나옴 | `approved` 전 `create_project` 금지. AI가 조작한 값을 중앙 승인 증명으로 취급 금지 |
| `visibility` | 계약상 전체 공개 값 | 고정 + 중앙 플랫폼 | 묻지 않음. 실제 값이 미확정이면 생성 금지 |
| `template_id` | 승인된 식별자 | 중앙 플랫폼 | 미확정이면 생성 금지 |

## 4. 자동으로 정하는 필드
정의: `question-flow.json`의 `autoDecide`. 사용자가 확정 질문에서 `고칠 부분이 있어요`로 직접 입력하면 그 값으로 바꾼다.

| 필드 | 값 | 규칙 |
| --- | --- | --- |
| `edit_who` | `department_staff / admins` | 목표치 입력은 `admins`, 실적 보정·메모는 `department_staff` |
| `file_uploader` | `department_staff` | 엑셀 파일 올리기를 고르면 |
| `target_source` | `company / file / app_input` | 달성률이 필요할 때만. 사내 자료 목록에 목표 자료가 있으면 `company`, 없으면 `app_input`(입력 질문에서 `목표치 입력` 미리 선택), 엑셀로 있다고 하면 `file` |
| `metrics` | `amount / achievement / count / growth` | 기능에 맞춰 금액·건수·증감, 요청에 목표·달성이 있으면 `achievement` 추가 |
| `breakdown` | `department` | 부서별 비교 기능이 있을 때 |
| `period` | `last_12_months / last_3_years` | 기본 최근 1년, 증감이 있으면 최근 3년 |
| `refresh` | `daily / on_upload` | 회사·외부 자료는 하루 한 번, 앱에서 올린 파일은 올릴 때마다 |
| `public_source` | 출처 이름 | 지표에 맞는 공공 출처를 AI가 추천 |
| `public_link` | `side / overlay` | 기본 따로 참고, 단위·기간이 같으면 겹쳐 보기 |
| `source_roles` | `fill_gap` | 회사 자료와 올린 파일을 함께 쓸 때 |
| `sales_basis` | `recognized` | 업무 자료가 매출·계약일 때. 숫자가 달라지는 값이라 요약표에서 굵게 표시 |

## 5. 화면 미리보기
- 기능 예시와 디자인 시안은 HTML 템플릿 하나로 만든 샘플 데이터 페이지 **한 장**(`gscode-preview-*/preview.html`, 시스템 임시 폴더)으로 보여 준다. 처음 한 번 만들고 이후에는 같은 파일의 작은 기획 설정(단계·기능·디자인·변경 요청)만 갱신한다. 기획이 끝나면 정리한다.
- 표시: 호스트의 내장 미리보기(Claude Desktop Code의 Browser pane)에 file URL로 열고, 갱신 뒤 같은 URL로 다시 불러온다. 페이지는 스크립트 없이 완성된 화면이다. 자동으로 열 수 없으면 '화면 미리보기를 클릭해 디자인을 확인해주세요.'와 `[화면 미리보기](file URL)` 링크만 준다. 도구 성공 응답은 사용자 화면 표시 확인이 아니다.
- 미리보기 화면에는 질문·선택 컨트롤이 없다. 선택은 채팅의 AskUserQuestion에서만 받는다. 수치·차트·표는 샘플이며 하단에 샘플 표시가 들어간다.
- 유사 앱은 MCP에 실제 `app_url`이 있을 때만 링크를 준다. 실제로 접근·확인하지 않은 화면을 실제 앱 화면으로 보여 주지 않는다.

## 6. 자료 조회와 연결
- `search_data_sources`는 자료 확인 결과에 회사 내부 자료가 들어오면 한 번 호출한다. 결과는 `data_lookup` 네 상태로 기록하고, `access_status`·`allowed_operations`는 그대로 보존한다. 달성률이 필요하면 이 결과로 목표 자료 유무도 판단한다.
- `data_connection`: 승인 확인 시 `approved`, 미승인이지만 플랫폼 정책이 샘플 자료 개발을 허용하면 `deferred_sample`, 둘 다 확인되지 않으면 `unconfirmed`. `unconfirmed`이면 생성 가능 여부를 확정하지 않는다(생성 불가로 단정하지도 않는다).
- 생성 조건은 `contracts/mcp-tools.md` 3.5의 필수 입력과 플랫폼 정책에서만 온다. 자료 승인 자체는 `create_project` 입력이 아니다.
- 기획 초안은 기존 `PLAN.md`를 덮어쓰지 않는다. 있으면 `PLAN.draft.md`(`-2`, `-3`…)에 쓴다.

## 7. 중앙 플랫폼 협의 (OPEN)
- 전체 공개 `visibility`의 실제 값, 템플릿 조회·결정 경로, 데이터 승인의 실제 절차
- 검증 가능한 생성 승인 기록과 서버 측 승인 게이트
- `create_project` 호출 시 GitLab 초대 메일 발송 범위(요청한 사용자 한 명인지)
- 유사 앱의 실제 화면/URL 제공 경로 및 기존 앱 확장 요청 흐름
