---
name: local-e2e-data
description: 로컬 E2E 환경(루트 compose의 PostgreSQL)에서 사용자가 "내 역할 승인자로 바꿔줘", "관리자로 바꿔줘", "승인할 수 있게 요청자 바꿔줘", "지금 프로젝트·공개 요청 상태 보여줘"처럼 말할 때 쓴다. 계정 하나로 E2E를 진행하도록 역할을 전환하고, 자기 요청 승인 금지를 피하려고 요청자를 시드 회원으로 바꾸고, 테스트 데이터를 조회한다.
---

# 로컬 E2E 테스트 데이터

계정 하나로 역할을 바꿔 가며 테스트한다. 배경은 [로컬 통합 테스트 가이드](../../../docs/wiki/03-conventions/local-e2e.md) 5절에 있다.

## 반드시 지킬 것

- **로컬 E2E DB에만 쓴다.** 저장소 루트의 `docker compose exec postgres`로만 접속한다. 개발·운영 DB나 다른 compose 프로젝트에는 실행하지 않는다.
- **로컬 테스트용 역할 전환은 `role`만 바꾼다.** Redis의 사용자별 폐기 표식(epoch)은 그대로 둔다. 세션 무효화를 시험할 때는 Redis epoch도 교체하는 사용자·역할 관리 API(`PATCH /api/v1/users/{userId}/role`)를 쓰고 다시 로그인한다.
- **스키마를 바꾸지 않는다.** `ALTER`, `DROP`, `TRUNCATE`를 쓰지 않는다. 처음 상태로 돌리려면 `local-e2e-down` 스킬로 초기화한다.
- 바꾸기 전에 대상 행을 조회해 보여 주고, 바꾼 뒤 결과를 다시 조회해 확인한다.

## 접속

```sh
docker compose exec -T postgres psql -U gscode -d gscode -c "<SQL>"
```

## 자주 쓰는 작업

회원 확인. 시드 회원 1은 `로컬 개발자`, 2는 `로컬 승인자`이고, 실제 Azure 계정은 처음 로그인할 때 `DEVELOPER`로 등록된다. 사용자의 회원 ID를 모르면 1·2를 뺀 회원 중에서 고르고, 여럿이면 사용자에게 묻는다.

```sql
SELECT member_id, name, email, role, status FROM member ORDER BY member_id;
```

역할 전환(`DEVELOPER`, `REVIEWER`, `ADMIN`):

```sql
UPDATE member SET role = 'REVIEWER' WHERE member_id = <회원 ID>;
```

- 배포 플랫폼은 승인 권한을 DB의 현재 역할로 판단하므로 바로 반영된다.
- 토큰의 `roles`는 발급 당시 값이다. 배포 프론트(https://localhost:5173)를 새로고침하면 새 역할이 담긴 토큰을 받는다. 화면 메뉴·권한은 토큰의 역할을 따르므로 새로고침하라고 안내하고, Swagger를 쓰면 새 토큰으로 Authorize를 바꾸라고 안내한다.

공개 요청의 요청자를 시드 회원 1로 교체. 자기 요청은 승인할 수 없어서(ERR-COMMON-03) 승인 전에 한다.

```sql
SELECT publish_request_id, app_id, requester_id, status FROM publish_request ORDER BY publish_request_id DESC;
UPDATE publish_request SET requester_id = 1 WHERE publish_request_id = <요청 ID> AND status = 'PENDING';
```

상태 조회:

```sql
SELECT app_id, name, domain, status, repo_url, develop_image_name, deploy_image_name FROM app ORDER BY app_id;
SELECT publish_request_id, app_id, requester_id, reviewer_id, status, image_name, closed_at FROM publish_request ORDER BY publish_request_id;
```

앱 전용 DB(ADR 0035, 가이드 3-1절 「앱 전용 DB」) 조회. `DROPPED`가 아닌 행이 용량 예약이다. 실제 DB와 앱 역할은 같은 PostgreSQL에 있다. 앱 DB 안의 데이터는 읽지 않고, 사용자가 원할 때만 이름을 확인한다.

```sql
SELECT app_database_id, app_id, env, name, status, deployment_id, publish_request_id, size_bytes, migration_duration_ms, backup_key
  FROM app_database ORDER BY app_database_id DESC;
SELECT datname FROM pg_database WHERE datname LIKE 'app\_%' ORDER BY datname;
SELECT rolname, rolconnlimit FROM pg_roles WHERE rolname LIKE 'app-%' ORDER BY rolname;
```

`app_database`가 없다는 오류가 나면 로컬 DB에 [DB 변경 0010](../../../docs/wiki/02-architecture/db-changes/0010-2026-10-29-app-database.md)이 적용되지 않은 것이다. 사용자에게 알리고 적용할지 묻는다.

컬럼 이름이 다르다는 오류가 나면 `\d app`처럼 테이블 구조를 먼저 확인하고 고친다.
