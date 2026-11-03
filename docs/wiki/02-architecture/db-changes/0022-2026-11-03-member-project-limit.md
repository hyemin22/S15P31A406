# 0022. 회원별 프로젝트 상한(`member.project_limit`)

- 날짜: 2026-11-03
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-459(관리자가 사용자별 프로젝트 개수 상한 조정)
- 운영 적용 상태: ✅ 적용됨(2026-11-03, 정예준, `db-init.sh --seed`, 0021 다음)

## 무엇이 왜 바뀌나

현업자 1인당 폐기되지 않은 프로젝트는 최대 5개였고, 이 값은 배포 플랫폼 코드에 고정돼 있었습니다. 기본은 5개로 두고, 더 필요하거나 줄여야 하는 사용자만 관리자가 운영 관리 「사용자 · 역할」 화면에서 바꾸도록 회원마다 상한을 저장합니다.

| 종류 | 객체 |
| --- | --- |
| 컬럼 | `member.project_limit integer NOT NULL DEFAULT 5` |
| 제약 | `ck_member_project_limit`: 0~100 |

- **기본값**: 기존 회원과 새로 가입하는 회원 모두 5입니다. 따라서 적용 직후의 동작은 지금과 같습니다.
- **쓰기**: 인증 서버의 USER-06(`PATCH /api/v1/users/{userId}/project-limit`, 관리자)만 바꿉니다. 값을 낮춰도 이미 담당한 프로젝트는 그대로이고, 다음 등록부터 막습니다.
- **읽기**: 배포 플랫폼이 프로젝트 등록(PROJ-04) 때 회원 행을 잠근 뒤 이 값과 폐기되지 않은 프로젝트 수를 비교하고(넘으면 ERR-PROJ-06), 내 대시보드(PROJ-08)의 `summary.projectLimit`으로 돌려줍니다. 인증 서버의 사용자 응답(USER-02·03·05·06)에도 `projectLimit`이 있습니다.
- 영향받는 모듈: 인증 서버(읽기·쓰기), 배포 플랫폼(읽기, `ddl-auto=validate`로 검사). 운영 관리 백엔드는 이 컬럼을 읽지 않습니다(운영 관리 화면은 인증 서버 API를 부릅니다).

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고(`\restrict` 난수 줄 제외), up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0021이 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 상수 기본값이 있는 컬럼 추가는 PostgreSQL 11부터 테이블을 다시 쓰지 않으므로 `member`에 아주 짧은 배타 잠금만 걸립니다. 제약 추가는 기존 행을 한 번 훑지만 회원은 몇백 행입니다.

**배포 순서**: 이 up을 먼저 적용한 뒤 새 인증 서버·배포 플랫폼을 배포합니다. 새 배포 플랫폼은 기동할 때 이 컬럼이 없으면 실패합니다.

```sql
-- 0022 up: 회원별 프로젝트 상한
BEGIN;
ALTER TABLE "member" ADD COLUMN IF NOT EXISTS "project_limit" integer NOT NULL DEFAULT 5;
ALTER TABLE "member" DROP CONSTRAINT IF EXISTS "ck_member_project_limit";
ALTER TABLE "member" ADD CONSTRAINT "ck_member_project_limit" CHECK ("project_limit" BETWEEN 0 AND 100);
COMMENT ON COLUMN "member"."project_limit" IS '폐기되지 않은 프로젝트를 담당할 수 있는 최대 개수(기본 5, 0~100). 관리자가 사용자별로 바꾼다(USER-06)';
COMMIT;
```

## down

새 컬럼을 쓰는 인증 서버·배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 배포 플랫폼이 떠 있으면 기동 검사가 실패하고, 새 인증 서버는 사용자 목록을 읽지 못합니다).

- **되돌릴 수 없는 부분**: 관리자가 사용자별로 바꾼 상한이 지워지고, 모두 코드에 고정된 5개로 돌아갑니다. 상한을 5보다 높여 6개 이상 담당한 사용자는 프로젝트가 그대로 남지만 5개 아래로 줄기 전까지 새로 만들 수 없습니다.

```sql
-- 먼저 확인: 기본값과 다른 상한을 받은 회원(지워질 설정)
-- SELECT member_id, name, project_limit FROM member WHERE project_limit <> 5;
BEGIN;
ALTER TABLE "member" DROP CONSTRAINT IF EXISTS "ck_member_project_limit";
ALTER TABLE "member" DROP COLUMN IF EXISTS "project_limit";
COMMIT;
```

## 적용 후 확인

```sql
-- project_limit | integer | NO | 5
SELECT column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'member' AND column_name = 'project_limit';

-- ck_member_project_limit
SELECT conname FROM pg_constraint WHERE conrelid = 'member'::regclass AND contype = 'c' ORDER BY conname;

-- 모든 회원이 5(적용 직후)
SELECT project_limit, count(*) FROM member GROUP BY project_limit;
```

## 운영 적용 상태

✅ 적용됨: 2026-11-03, 정예준, `infra/k8s/eks/db-init.sh --seed`(0021 다음). 새 인증 서버·배포 플랫폼을 릴리스하기 전에 먼저 적용했습니다. 적용 후 확인 쿼리로 `project_limit | integer | NO | 5`, 제약 `ck_member_project_limit`, 컬럼 설명, 기존 회원 7명이 모두 5인 것을 확인했고, 적용 뒤에도 운영 인증 서버·배포 플랫폼·운영 관리 pod는 재시작 없이 정상이었습니다.
