# 프로젝트 생성 요청과 거절 처리

`gscode-plan`이 사용자가 확정 질문에서 `이대로 만들기`를 고른 뒤 배포 플랫폼 MCP의 `create_project`를 부르고, 플랫폼이 요청을 거절했을 때 따르는 규칙이다. 계약은 실제 구현 기준인 `development-guardrail/tests/gscode-plan/contracts/mcp-tools.md`(저장소)를 따른다.

## 1. 요청 값 (묻지 않고 정한다)

| 필드 | 값을 정하는 방법 | 승인 범위 |
| --- | --- | --- |
| `name` | 사용자가 정한 앱 이름(한국어 가능, 100자 이하) | 포함 |
| `domain` | AI가 요청 내용으로 영문 주소 후보를 만들고 `check_project_name`이 `available: true`라고 한 첫 값 | 제외(기술 사항). 확정 질문에 서비스 주소로만 보여 준다 |
| `type` | 템플릿과 짝으로 frontend → `STATIC_WEBSITE`, fullstack → `FE_BE` (플랫폼 도구 설명의 대응). 다른 짝이나 `FE_ONLY`·`FE_BE_DB`는 플랫폼이 거절한다. 앱 DB가 필요해도 fullstack → `FE_BE`다 | 앱 구성의 의미만 포함 |
| `category` | 대시보드 기능이 있으면 `DASHBOARD`, 아니면 `ETC` | 제외 |
| `templateId` | `list_templates`에서 앱 구성과 이름이 같은 템플릿(`frontend`/`fullstack`)의 번호 | 제외 |
| `description` | 기획 요약(2000자 이하, 기획서 전체는 저장소 `PLAN.md`) | 기획 내용으로 포함 |
| `dataSourceIds` | 보내지 않는다. 자료 후보는 PLAN에만 적는다(권한 의미 확인 전) | — |

`visibility`, `plan`, 멱등 키 같은 필드는 없다. 보내면 거절된다. 템플릿이나 사용 가능한 주소를 얻지 못하면 값을 지어내지 않고 멈춘다.

## 2. 승인 범위

생성 승인을 받을 때 승인 범위(앱 이름, 앱 구성, 자료 연결 계획, 기획의 업무 결정)를 기록하고, 요청 직전에 비교한다. 바뀌었으면 보내지 않고 바뀐 것만 보여 주며 다시 승인받는다(`create_reapproval`). 주소·템플릿 번호·분류처럼 기술 사항만 바뀐 것은 범위 안이다.

## 3. 거절 해석

| 응답 | 판단 |
| --- | --- |
| `isError`, `structuredContent` 없음, `플랫폼 API를 부르지 못했습니다` | **접수 여부 모름.** 다시 보내지 않는다. `list_projects`로 그 주소의 프로젝트를 찾고, 있으면 `get_project`로 확인해 생성된 것으로 본다. 없으면 `requestUnknown`으로 알린다 |
| `isError`, `structuredContent` 없음, `input validation failed` | 요청 모양 오류(클라이언트 잘못). 아무것도 만들어지지 않았다. 멈춘다 |
| `structuredContent.error.code` = `ERR-COMMON-01` + `fields[{field, reason}]` | `fields`에 반환된 각 필드의 오류를 아래 「4. 필드·코드별 처리」 표에 따라 처리한다. |
| 그 밖의 `error.code` | 아래 「필드·코드별 처리」 표를 따른다. |

`reason`은 사용자에게 그대로 보여 주지 않는다.

## 4. 필드·코드별 처리

| 문제 | 처리 | 사용자 질문 | 재승인 |
| --- | --- | --- | --- |
| `name` 필수·길이(`ERR-COMMON-01`), 이름 중복(`ERR-PROJ-02`) | 조건에 맞는 이름 두 개를 추천 | `fix_name` | 예 |
| `domain` 형식·예약어(`ERR-COMMON-01`), 주소 중복(`ERR-PROJ-04`) | 다음 주소 후보를 `check_project_name`으로 확인해 바꾼다 | 없음 | 아니요 |
| `description` 길이 | 요약을 줄인다 | 없음 | 아니요 |
| 템플릿 없음(`ERR-PROJ-03`), `templateId` 오류 | 멈춤(플랫폼 소유 값) | 없음 | - |
| 프로젝트 개수 상한(`ERR-PROJ-06`, 기본 5개) | 멈춤: 쓰지 않는 프로젝트를 정리하거나 관리자에게 상한 조정을 요청하도록 안내 | 없음 | - |
| 인증·권한(`ERR-COMMON-02/03`) | 멈춤: 다시 로그인 안내 | 없음 | - |
| GitLab 실패(`ERR-COMMON-07`) | 멈춤: 만들어진 것은 없다(플랫폼이 되돌림). 사용자가 다시 요청하면 처음부터 | 없음 | - |
| `type`, `category`, `dataSourceIds`, 모르는 필드·코드 | 멈춤(요청을 잘못 만든 것) | 없음 | - |

한 응답의 문제는 한꺼번에 판단한다. 하나라도 멈춤이면 고치지 않는다. 아니면 기술 보완 → 사용자 질문(한 번에 하나) → 필요하면 재승인 → **한 번만** 다시 요청한다. 한 번의 승인에서 호출은 보완 포함 최대 3번이다.

## 5. 생성된 뒤

- 성공 응답(HTTP 201)은 완성된 프로젝트다. 저장소, 기본 브랜치 보호, **회사 메일로 보낸 GitLab 초대**까지 끝나 있다. 생성 상태 조회 도구는 없다.
- 응답에 저장소 주소(`repoWebUrl`)가 있으면 생성 완료 안내(`created`)를 보낸다. 없으면 `get_project`로 한 번만 다시 읽고, 그래도 없으면 '만드는 중'(`creating`)으로 알리며 초대 메일이 오면 수락해 달라고 한다. 같은 요청을 다시 보내지 않고 반복 조회하지 않는다.
- 사용자가 초대를 수락했다고 하면 사용자의 Git 로그인으로 `git ls-remote <repoCloneUrl>`을 실행해 접근을 확인한다. 되면 `inviteAccepted`로 알리고 개발 단계로 넘어간다. 안 되면 `inviteNotYet`으로 수락을 다시 부탁한다. **수락 확인 전에는 개발을 시작하지 않는다.**
- GitLab 저장소를 직접 만들거나 초대를 보내지 않는다. 둘 다 배포 플랫폼의 일이다.

## 6. 결과 안내 방식

처리 결과와 다음 행동은 [응답 스타일](response-style.md)의 「생성 결과와 실패」에 따라 안내한다.
