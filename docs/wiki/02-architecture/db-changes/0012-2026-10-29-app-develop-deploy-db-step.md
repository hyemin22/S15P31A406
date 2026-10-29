# 0012. 확인용 배포의 테스트 DB 단계와 실패 사유(`app.develop_deploy_db_step`, `app.develop_deploy_error`)

- 날짜: 2026-10-29
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-346(확인용 배포에 테스트 DB 복제·마이그레이션 연결), [ADR 0035](../adr/0035-app-database-rds-iam-versioned-clone.md)(3·6·14절, 작업 나누기 6번)
- 운영 적용 상태: 📅 계획: 이 컬럼을 쓰는 배포 플랫폼 백엔드(S15P31A406-346)를 운영에 릴리스하기 전에 적용

## 무엇이 왜 바뀌나

앱 전용 DB를 켠 앱의 확인용 배포는 빌드가 성공한 뒤 플랫폼이 비동기로 테스트 DB를 준비합니다(앱 DB 준비 → 테스트 DB 만들기·복제 → release 커밋·마이그레이션 → 새 pod 기동·테스트 DB 교체). DEP-06·09가 이 「DB 단계」와 실패 사유를 보여 줘야 하는데, 지금 `app`에는 최근 배포의 상태(`develop_deploy_status`)와 배포 ID만 있습니다. `app_database`에는 오류 칸이 없고, 용량 부족(ERR-ADB-01)·라우팅 대기 시간 초과처럼 `app_database` 행이 생기기 전에 끝나는 실패도 있습니다. 그래서 최근 확인용 배포 한 건의 요약에 두 열을 더합니다(사용자 결정 2026-10-29, 추천안 A).

| 종류 | 객체 |
| --- | --- |
| 열거형 | `dev_deploy_db_step` (`PREPARE_APP`, `CREATE_DATABASE`, `MIGRATE`, `ACTIVATE`) |
| 컬럼 | `app.develop_deploy_db_step dev_deploy_db_step` NULL 허용, 기본값 없음 |
| 컬럼 | `app.develop_deploy_error text` NULL 허용, 기본값 없음 |

| `develop_deploy_db_step` | 뜻 | DEP-06 `database.label` |
| --- | --- | --- |
| `PREPARE_APP` | `app.yaml`의 `appDatabase: true` 커밋, `<앱>-routing` Synced·Healthy 대기, DB 역할·Pod Identity 연결(로컬 Secret) | 앱 DB 준비 |
| `CREATE_DATABASE` | 용량 예약(2차 차단)·테스트 DB 만들기·공개 DB 복제 | 테스트 DB 만들기 |
| `MIGRATE` | release 커밋(`database: {name, env: dev}`)과 PreSync 마이그레이션 Job | 마이그레이션 |
| `ACTIVATE` | 마이그레이션이 끝남. 새 pod가 뜨면 새 테스트 DB를 쓰고(activate) 이전 테스트 DB를 지움. 성공하면 이 단계에 머묾 | 새 버전 기동 |

- 실패하면 `develop_deploy_status`가 `FAILED`이고 `develop_deploy_db_step`은 실패한 단계에 머뭅니다. `develop_deploy_error`에는 플랫폼이 정한 문구와, 마이그레이션 실패면 Flyway 로그 끝 100줄(비밀값 가림, 최대 16,000자)을 남깁니다.
- 새 확인용 배포를 요청하면(DEP-01) 두 열을 지웁니다. 앱 DB를 쓰지 않는 배포는 두 열이 비어 있습니다. 이력은 남기지 않습니다(`develop_deploy_status`와 같은 방식, [ADR 0031](../adr/0031-dev-deploy-status-summary-in-db.md)).
- 이름은 같은 테이블의 `develop_deploy_status`·`develop_deployment_id`에 맞춰 `develop_deploy_` 접두사를 씁니다. 열거형 이름은 사용자 결정대로 `dev_deploy_db_step`입니다.
- 영향받는 모듈: 배포 플랫폼(읽기·쓰기, `ddl-auto=validate`로 컬럼을 검사). 인증 서버·운영 관리는 이 컬럼을 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0011이 적용된 DB에 실행합니다(0011과 겹치는 객체는 없습니다). 다시 실행해도 같은 결과입니다. 기본값 없는 NULL 컬럼 추가라 테이블을 다시 쓰지 않으며, `app`에 아주 짧은 배타 잠금만 걸립니다.

```sql
-- 0012 up: 확인용 배포의 테스트 DB 단계와 실패 사유
BEGIN;
DO $$
BEGIN
  CREATE TYPE "dev_deploy_db_step" AS ENUM ('PREPARE_APP', 'CREATE_DATABASE', 'MIGRATE', 'ACTIVATE');
EXCEPTION
  WHEN duplicate_object THEN NULL;
END
$$;
ALTER TABLE "app" ADD COLUMN IF NOT EXISTS "develop_deploy_db_step" "dev_deploy_db_step";
ALTER TABLE "app" ADD COLUMN IF NOT EXISTS "develop_deploy_error" text;
COMMENT ON COLUMN "app"."develop_deploy_db_step" IS '최근 확인용 배포의 테스트 DB 단계(PREPARE_APP: 앱 DB 준비, CREATE_DATABASE: 테스트 DB 만들기·복제, MIGRATE: release 커밋·마이그레이션, ACTIVATE: 새 pod 기동·테스트 DB 교체). 실패했으면 실패한 단계, 성공했으면 ACTIVATE. 앱 DB를 쓰지 않는 배포는 NULL(ADR 0035)';
COMMENT ON COLUMN "app"."develop_deploy_error" IS '최근 확인용 배포를 플랫폼 쪽에서 실패로 끝낸 사유(테스트 DB 단계 실패, 마이그레이션 로그 끝부분, 비밀값 가림). 없으면 NULL';
COMMIT;
```

## down

이 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 버전이 떠 있으면 기동 검사가 실패합니다).

- **되돌릴 수 없는 부분**: 최근 확인용 배포의 테스트 DB 단계와 실패 사유가 지워집니다. 테스트 DB 자체(`app_database`)와 배포 상태는 그대로입니다.

```sql
BEGIN;
ALTER TABLE "app" DROP COLUMN IF EXISTS "develop_deploy_error";
ALTER TABLE "app" DROP COLUMN IF EXISTS "develop_deploy_db_step";
DROP TYPE IF EXISTS "dev_deploy_db_step";
COMMIT;
```

## 적용 후 확인

```sql
-- develop_deploy_db_step | USER-DEFINED | dev_deploy_db_step | YES
-- develop_deploy_error   | text         | text               | YES
SELECT column_name, data_type, udt_name, is_nullable
FROM information_schema.columns
WHERE table_name = 'app' AND column_name IN ('develop_deploy_db_step', 'develop_deploy_error')
ORDER BY column_name;

-- PREPARE_APP, CREATE_DATABASE, MIGRATE, ACTIVATE
SELECT string_agg(enumlabel, ', ' ORDER BY enumsortorder)
FROM pg_enum WHERE enumtypid = 'dev_deploy_db_step'::regtype;
```

## 운영 적용 상태

- **📅 계획**: 운영에 아직 적용하지 않았습니다. 확인용 배포 테스트 DB 연결(S15P31A406-346)을 넣은 배포 플랫폼 백엔드를 운영에 릴리스하기 **전에** [운영 수동 적용 절차](README.md#운영-수동-적용-절차)대로 `infra/k8s/eks/db-init.sh --seed`로 up과 「적용 후 확인」 쿼리를 실행합니다. 0011(나건우 님)과 순서는 상관없지만 번호 순서(0011 → 0012)로 적용합니다.
