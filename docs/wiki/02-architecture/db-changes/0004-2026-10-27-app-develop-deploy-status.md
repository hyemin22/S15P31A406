# 0004. 앱의 최근 확인용 배포 상태 추가

- 날짜: 2026-10-27
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-290(확인용 배포 진행 상태 표시와 빌드 로그 조회)
- 운영 적용 상태: 📅 계획: 이 컬럼을 쓰는 배포 플랫폼 백엔드를 운영에 릴리스하기 전에 적용

## 무엇이 왜 바뀌나

배포 포털의 앱 상세·대시보드가 확인용(개발) 배포의 진행 상태(빌드 중·반영 중·성공·실패·취소)를 보여 주도록, 앱마다 가장 최근 확인용 배포 한 건의 상태와 배포 ID를 `app`에 둡니다.

| 종류 | 객체 |
| --- | --- |
| 열거형 | `develop_deploy_status` (`BUILDING`, `DEPLOYING`, `SUCCEEDED`, `FAILED`, `CANCELED`) |
| 컬럼 | `app.develop_deploy_status develop_deploy_status` NULL 허용, 기본값 없음 |
| 컬럼 | `app.develop_deployment_id VARCHAR(64)` NULL 허용, 기본값 없음 |

- 배포 이력은 지금처럼 Jenkins 빌드 기록에 두고([ADR 0010](../adr/0010-jenkins-build-record-dispatch-job.md)), DB에는 목록 화면이 앱마다 Jenkins를 부르지 않도록 최근 한 건의 요약만 둡니다([ADR 0031](../adr/0031-dev-deploy-status-summary-in-db.md)). 배포 이력 테이블은 만들지 않습니다.
- 갱신 시각 컬럼은 두지 않습니다. 상태는 결과를 알리는 쪽(Jenkins 웹훅 HOOK-01, Argo CD 웹훅 HOOK-04, 배포 취소 DEP-16)이 배포 ID가 같고 진행 중일 때만 바꾸므로 시각으로 순서를 가릴 필요가 없습니다. 상태가 바뀌면 기존 트리거가 `app.updated_at`을 갱신합니다.
- 이름은 같은 테이블의 `develop_image_name`(개발 배포 이미지)에 맞춰 `develop_` 접두사를 씁니다. 상태 값의 이름은 DEP-06의 배포 상태(`SUCCEEDED`, `FAILED`, `CANCELED`)와 맞춥니다.
- 배포 ID는 `{앱 ID}-{UUID 32자리}`라 최대 52자입니다(앱 ID는 bigint 최대 19자리). 여유를 두어 64자로 둡니다.
- 이미 있는 앱은 두 컬럼이 비어 있고, 화면은 이전처럼 개발 배포 이미지(`develop_image_name`) 유무로만 보여 줍니다. 다음 확인용 배포부터 채워집니다.
- 영향받는 모듈: 배포 플랫폼(읽기·쓰기, `ddl-auto=validate`로 컬럼을 검사). 인증 서버·운영 관리는 이 컬럼을 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0003이 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 기본값 없는 NULL 컬럼 추가라 테이블을 다시 쓰지 않으며, `app`에 아주 짧은 배타 잠금만 걸립니다.

```sql
-- 0004 up: 앱의 최근 확인용 배포 상태
BEGIN;
DO $$
BEGIN
  CREATE TYPE "develop_deploy_status" AS ENUM ('BUILDING', 'DEPLOYING', 'SUCCEEDED', 'FAILED', 'CANCELED');
EXCEPTION
  WHEN duplicate_object THEN NULL;
END
$$;
ALTER TABLE "app" ADD COLUMN IF NOT EXISTS "develop_deploy_status" "develop_deploy_status";
ALTER TABLE "app" ADD COLUMN IF NOT EXISTS "develop_deployment_id" varchar(64);
COMMENT ON COLUMN "app"."develop_deploy_status" IS '최근 확인용(개발) 배포 상태(BUILDING/DEPLOYING/SUCCEEDED/FAILED/CANCELED). 요청한 적이 없으면 NULL. 이력은 Jenkins 빌드 기록';
COMMENT ON COLUMN "app"."develop_deployment_id" IS '최근 확인용(개발) 배포 ID({앱 ID}-{UUID 32자리}). 요청한 적이 없으면 NULL';
COMMIT;
```

## down

이 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 버전이 떠 있으면 기동 검사가 실패합니다).

- **되돌릴 수 없는 부분**: 앱마다 최근 확인용 배포의 상태와 배포 ID가 지워집니다. 배포 이력과 이미지는 Jenkins 빌드 기록과 `develop_image_name`에 남으므로 화면은 이전처럼 동작합니다.

```sql
BEGIN;
ALTER TABLE "app" DROP COLUMN IF EXISTS "develop_deployment_id";
ALTER TABLE "app" DROP COLUMN IF EXISTS "develop_deploy_status";
DROP TYPE IF EXISTS "develop_deploy_status";
COMMIT;
```

## 적용 후 확인

```sql
-- develop_deploy_status | USER-DEFINED | develop_deploy_status | YES
-- develop_deployment_id | character varying | varchar | YES (64)
SELECT column_name, data_type, udt_name, is_nullable, character_maximum_length
FROM information_schema.columns
WHERE table_name = 'app' AND column_name IN ('develop_deploy_status', 'develop_deployment_id')
ORDER BY column_name;

-- BUILDING, DEPLOYING, SUCCEEDED, FAILED, CANCELED
SELECT string_agg(enumlabel, ', ' ORDER BY enumsortorder)
FROM pg_enum WHERE enumtypid = 'develop_deploy_status'::regtype;
```

## 운영 적용 상태

- **✅ 적용됨**: 2026-10-28, 정예준 (yejun614) 승인으로 [운영 수동 적용 절차](README.md#운영-수동-적용-절차)대로 `infra/k8s/eks/db-init.sh --seed`(앱 계정 `gscode_app`)로 up과 「적용 후 확인」 쿼리를 실행했습니다. 확인용 배포 상태 기능(S15P31A406-290)을 넣은 배포 플랫폼 백엔드를 운영에 릴리스하기 전에 적용했습니다.
- **확인 결과**: `develop_deploy_status` = `USER-DEFINED`(`develop_deploy_status`), `YES` / `develop_deployment_id` = `character varying`, 64, `YES` / 열거형 값 `BUILDING, DEPLOYING, SUCCEEDED, FAILED, CANCELED`.
