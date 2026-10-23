# GSCode 기획 필드 계약 (PROVISIONAL)

## 1. 목적
Claude Code·Codex에서 `gscode-plan` Skill이 대화로 기획할 때 묻는 단계, 기록하는 필드, 검증 규칙을 정한다. 이 계약은 Skill 동작 명세이며 **MCP 서버가 기획 UI를 제공한다는 의미는 아니다**. 구현: `skills/gscode-plan/SKILL.md`, 질문 정의 `skills/gscode-plan/references/question-flow.json`, 응답 형식 `skills/gscode-plan/references/response-style.md`, 클라이언트별 표시 `skills/gscode-plan/references/clients.md`, 화면 미리보기 `skills/gscode-plan/scripts/preview.ps1` + `assets/`. 플랫폼 도구는 같은 폴더의 `mcp-tools.md`를 따른다.

## 2. 단계
1. `similar`: `list_projects`로 유사 앱 조회. 결과가 있으면 사용/새로 만들기/확인 후 결정/확장 문의. 0건·조회 실패는 묻지 않고 기록만 한다.
2. `features`: 기능 선택(복수). 필요하면 화면 미리보기로 기능 예시를 먼저 보여 준다.
3. `design`: 고른 기능을 조합한 시안 A·B·C 중 선택. 시안을 고르지 않은 변경 요청은 세 시안을 갱신한 뒤 디자인만 다시 묻는다. 시안을 고르면서 낸 변경 요청은 그 시안에 반영하고 `design_review`로 바뀐 화면을 확인받는다. A·B·C를 다시 고르게 하지 않으며, 확인 전에는 다음 단계로 가지 않는다.
4. `data`: 질문 두 개. 요청에서 짐작한 자료가 맞는지 확인하고(요청 지표와 의미가 다른 자료면 `meaningCheck` 형태), 앱에서 입력하거나 올릴 것을 묻는다. 화면 표시 세부는 4절 규칙으로 자동으로 정하고, 구현·보안에 영향을 주는 조건은 4.1절의 추천값으로 둔다.
5. `review`: 앱 이름을 정하고, `list_templates`·`check_project_name`으로 요청 값을 준비한 뒤 요약표와 함께 확정·추천 조건 확인·생성 승인을 한 질문으로 묻는다.
6. `create`: `이대로 만들기`면 PLAN 초안 작성 → `create_project` → 저장소 주소가 없으면 `get_project` 1회 → 회사 이메일의 GitLab 초대 수락 안내 → 수락 확인 뒤 개발 단계로.

## 3. 필드와 검증
| 필드 | 값 | 출처 | 필수조건 |
| --- | --- | --- | --- |
| `similar_app_decision` | `reuse / new / review / extend / none` | 사용자 | 유사 앱 검색 결과가 있을 때 분기 선택 필수. `review`는 결정 완료 아님 |
| `features` | `trend / departments / kpi / table` + 직접 입력 | 사용자(추천 기본값) | 1개 이상 |
| `design_choice` | `one-screen / tabs / analysis` | 사용자 | 필수 |
| `preview_change_request` | string? | 사용자 | 변경 요청이 있으면 미리보기 갱신 후 디자인 재확인(시안을 함께 골랐으면 `design_review`) |
| `design_review` | `approved / reverted` | 사용자 | 고른 시안에 변경 요청을 반영했을 때 필수. 받기 전에는 `data` 단계로 가지 않음 |
| `preview_reviewed` | boolean | 사용자 응답 | 디자인 질문에 답했고, 변경 요청을 반영했으면 `design_review`까지 답했을 때만 true |
| `requested_metric` | string | 요청에서 확인 | 사용자가 말한 지표 이름 원문. 다른 자료로 바꿔도 지우지 않음 |
| `data_meaning` | `same / keep_requested / use_alternative / none` | 사용자(`meaningCheck`) | 요청 지표와 재는 값이 다른 자료를 제안할 때 필수. `use_alternative` 전에는 대체 자료를 요청 지표처럼 기록 금지 |
| `public_source` | 제공기관·의미·주요 항목·공식 링크·인증·이용 조건 | AI 조사 + 사용자 확인 | 외부 자료일 때. 확인 못 한 칸은 `확인 필요` |
| `source_verification` | `verified / unverified` | AI 조사 | 확인하지 못한 자료를 있다고 기록 금지 |
| `data_sources_requested` | `internal / file / public_api / none` 목록 | AI 짐작 + 사용자 확인 | 필수. 직접 입력이면 다시 해석, 짐작할 수 없으면 자료 종류를 고르게 함 |
| `data_subject` | `sales / contracts / targets / customers` + 직접 입력 | AI 짐작 + 사용자 확인 | 회사 내부 자료 또는 파일일 때 |
| `public_subject` | `economy / market / weather / public_stats` + 직접 입력 | AI 짐작 + 사용자 확인 | 외부 공개 자료일 때 |
| `data_input` | `read_only / targets / corrections_notes / file_upload` 목록 | 사용자 | 자료가 있으면 필수. `read_only`는 다른 값과 함께 고르지 않음 |
| `data_operation` | `read_only / write_requested` | `data_input`에서 따라 나옴 | 실제 수정 권한과 별개 |
| `edit_target` | `targets / corrections / notes` + 직접 입력 | `data_input`에서 따라 나옴 | 입력·수정이 있을 때 |
| `file_usage` | `planning_only / runtime_upload` | `data_input`에서 따라 나옴 또는 자동 | `엑셀 파일 올리기`면 `runtime_upload`, 아니면 `planning_only` |
| 자동 필드 | 4절 표 | AI(`autoDecide`) | PLAN에 값과 근거를 '자동'으로 기록, 확정 요약표에 '자동' 표시 |
| 추천 조건 | 4.1절 표(`data_scope_requested` 포함) | AI 추천(`recommendDefaults`) → 사용자 확인 | PLAN에 '추천 · 미확정'으로 기록. `plan_confirm`의 `approved`로만 '사용자 확인'. 따로 묻지 않음 |
| `recommended_conditions` | `pending / user_confirmed` | `plan_confirmed`에서 따라 나옴 | `approved`면 `user_confirmed`, 그 밖에는 `pending` |
| `data_lookup` | `found / none / forbidden / unavailable` | `list_data_sources` 결과 | 네 상태를 구분해 기록. `none`·`unavailable`을 '회사에 자료 없음'으로 해석 금지 |
| `data_connection` | `not_needed / approved / deferred_sample / unconfirmed` | AI 판단 + 플랫폼 안내 | 실제 자료 연결 계획. 프로젝트 생성 승인과 별개 |
| `project_display_name` | string(한국어 허용, 100자 이하) | 사용자 | 필수 |
| `project_type` | `frontend / fullstack` | AI 제안 | `create_project`의 `type`으로 대응(`STATIC_WEBSITE` / `FE_BE`). 사용자에게 묻지 않음 |
| `plan_confirmed` | `approved / revise / save_only` | 사용자(`control`) | `approved`가 곧 생성 승인. `revise`면 `revise_target` 항목만 다시 묻음 |
| `creation_approved` | `approved / declined` | `plan_confirmed`에서 따라 나옴 | `approved` 전 `create_project` 금지. AI가 조작한 값을 중앙 승인 증명으로 취급 금지 |
| 앱 접근 범위 | 사내 전용 고정 | 플랫폼 정책 | 요청 필드가 없다. 묻지 않고 확정 질문에 한 줄로 알림. '전체 공개'로 기록 금지 |
| `templateId`, `domain` | `list_templates` 번호, `check_project_name`이 사용 가능하다고 한 주소 | 플랫폼 도구 | 얻지 못하면 생성 요청을 만들지 않고 멈춤 |

## 4. 자동으로 정하는 필드
정의: `question-flow.json`의 `autoDecide`. 화면 표시 세부만 둔다. 요청에서 알 수 있으면 그 값이 먼저다. 사용자가 확정 질문에서 `고칠 부분이 있어요`로 직접 입력하면 그 값으로 바꾼다.

| 필드 | 값 | 규칙 |
| --- | --- | --- |
| `file_usage` | `planning_only / runtime_upload` | 엑셀 파일 올리기면 `runtime_upload`, 아니면 `planning_only` |
| `target_source` | `company / file / app_input` | 달성률이 필요할 때만. 사내 자료 목록에 목표 자료가 있으면 `company`, 없으면 `app_input`(입력 질문에서 `목표치 입력` 미리 선택), 엑셀로 있다고 하면 `file` |
| `metrics` | `amount / achievement / count / growth` | 기능에 맞춰 금액·건수·증감, 요청에 목표·달성이 있으면 `achievement` 추가. 지표 이름은 `requested_metric` 그대로 |
| `breakdown` | `department` + 요청의 비교 단위 | 부서별 비교 기능이 있을 때. 요청에 다른 단위(예: 지역)가 있으면 그 단위 |
| `public_link` | `side / overlay` | 기본 따로 참고, 단위·기간이 같으면 겹쳐 보기 |
| `source_roles` | `fill_gap` | 회사 자료와 올린 파일을 함께 쓸 때 |

### 4.1 추천만 하는 조건
정의: `question-flow.json`의 `recommendDefaults`. 구현·보안에 영향을 주므로 AI가 확정하지 않는다. PLAN에 '추천 · 미확정'으로 기록하고, 확정 요약표의 '확인할 조건' 줄에 `(추천)`으로 한 번에 보여 준다. `이대로 만들기`면 '사용자 확인', 직접 입력으로 바꾸면 '사용자 답', 그 밖에는 '추천 · 미확정'으로 남긴다.

| 필드 | 추천값 | 규칙 |
| --- | --- | --- |
| `period` | `last_12_months / last_3_years` | 최근 1년, 증감이 있으면 최근 3년 |
| `refresh` | `daily / on_upload` | 회사·외부 자료는 하루 한 번(외부 자료의 실제 갱신 주기보다 잦게 추천하지 않음), 앱에서 올린 파일은 올릴 때마다 |
| `data_scope_requested` | `all_departments` | 사내 전체 부서. 사내 사용 전제, '전체 공개' 금지. 외부 공개는 사용자가 요청할 때만 요청으로 기록 |
| `edit_who` | `department_staff / admins` | 목표치 입력은 `admins`, 실적 보정·메모는 `department_staff` |
| `file_uploader` | `department_staff` | 엑셀 파일 올리기를 고르면 |
| `sales_basis` | `recognized` | 업무 자료가 매출·계약일 때. 숫자가 달라지는 값이라 요약표에서 굵게 표시 |

## 5. 직접 입력
- 모든 질문에서 직접 입력을 받는다. 직접 입력은 `other` 같은 자리표시 값이 아니라 **입력한 글 그대로** 그 필드 값으로 기록하고 PLAN에 `(직접 입력)`으로 표시한다. 직접 입력한 기능은 화면 미리보기에 그 이름의 자리 패널로 나타난다(`-Spec` `custom`).
- `data_sources`의 직접 입력은 자료를 다시 짐작하는 근거로 쓴다.
- 진행 결정 질문(`control`: `similar_app`, `plan_confirm`, `revise_target`, `create_reapproval`)의 직접 입력은 뜻이 선택지 하나로 분명할 때만 기록하고 아니면 다시 묻는다. 생성 승인은 짐작하지 않는다.

## 6. 화면 미리보기
- 기능 예시와 디자인 시안은 HTML 템플릿 하나로 만든 샘플 데이터 페이지 **한 장**(`gscode-preview-*/preview.html`, 세션 작업 폴더 안)으로 보여 준다. 처음 한 번 만들고 이후에는 같은 파일의 작은 기획 설정(단계·기능·디자인·변경 요청)만 갱신한다. 기획이 끝나도 지우지 않고, 사용자가 지우라고 할 때만 정리한다.
- 앱 안 브라우저로 열지 못해도 생성 실패로 보지 않는다. 파일이 있는지 확인하고, 그 호스트에서 열리는 링크를 준다.
- 표시 방법은 클라이언트마다 다르다(`references/clients.md`). 도구 성공 응답은 사용자 화면 표시 확인이 아니다.
- 미리보기 화면에는 질문·선택 컨트롤이 없다. 수치·차트·표는 샘플이며 하단에 샘플 표시가 들어간다.
- 유사 앱은 `list_projects`가 돌려준 이름·설명·서비스 주소만 보여 준다. 실제로 확인하지 않은 화면을 실제 앱 화면으로 보여 주지 않는다.

## 7. 자료 조회와 연결
- `list_data_sources`는 자료 확인 결과에 회사 내부 자료가 들어오면 한 번 호출한다. 결과는 `data_lookup` 네 상태로 기록한다. 목록은 이 사용자의 사용 허가를 알려 주지 않으므로 실제 승인 상태는 '미확인'으로 기록한다. 달성률이 필요하면 이 결과로 목표 자료 유무도 판단한다.
- `create_project`의 `dataSourceIds`는 보내지 않고 후보 번호만 PLAN에 적는다.
- 조회 실패·자료 미승인·접근 범위 고정·자동 값·외부 출처 `확인 필요`는 생성 요청을 막지 않는다. 최종 허용은 플랫폼이 `create_project`를 검증해 정한다.
- 기획 초안은 기존 `PLAN.md`를 덮어쓰지 않는다. 있으면 `PLAN.draft.md`(`-2`, `-3`…)에 쓴다.

## 8. 중앙 플랫폼 협의 (OPEN)
- 데이터 소스 연결의 권한 의미, 샘플 자료로 먼저 개발하는 정책
- 검증 가능한 생성 승인 기록과 서버 측 승인 게이트
- GitLab 초대 메일 발송 범위(요청한 사용자 한 명인지)
- 기존 앱 확장 요청 흐름
