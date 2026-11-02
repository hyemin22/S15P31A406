# 0014. 확인용 주소에서 마지막으로 정상 기동한 release(`app.develop_healthy_deployment_id`)

- 날짜: 2026-11-02
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-398(재시작을 마지막 정상 release로, 재시작 전 점검과 기동 실패 감지)
- 운영 적용 상태: ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0013 다음)

## 무엇이 왜 바뀌나

운영 관리의 재시작은 확인용 주소가 가리키는 release의 실행을 다시 켭니다. 그 release가 실패한 확인용 배포(뜨지 못한 이미지, 지워진 테스트 DB를 향한 마이그레이션)여도 그대로 다시 띄워, 기동 확인 시간 초과까지 기다린 뒤 실패했습니다(운영 refining-news-22). `app`에는 최근 확인용 배포 한 건의 상태(`develop_deploy_status`)와 배포 ID만 있어, 그 배포가 실패했으면 그 전에 정상으로 떴던 release를 알 수 없습니다. 그래서 확인용 주소에서 마지막으로 정상 기동한 release의 배포 ID를 한 열에 둡니다.

| 종류 | 객체 |
| --- | --- |
| 컬럼 | `app.develop_healthy_deployment_id varchar(64)` NULL 허용, 기본값 없음 |

- 배포 플랫폼이 확인용 배포의 Argo CD 반영이 성공했다고 판정할 때(DEP-06의 `Deploy Dev` 성공) 그 배포 ID를 적습니다. 빌드는 성공했지만 배포 정의에 넣지 않은 배포(공개 심사 중 빌드 등)는 적지 않습니다.
- 운영 관리가 재시작하면 배포 플랫폼은 확인용 주소를 이 release로 되돌려 띄웁니다. 그 release 파일이 이미 지워졌으면 배포 정의 저장소 이력에서 되살립니다.
- 값이 없는 앱(이 변경 전에 배포한 앱)은 확인용 주소의 release가 실패로 끝난 최근 배포가 아니면 그 release를 정상으로 봅니다. 그래서 up은 기존 행을 채우지 않습니다.
- 이름은 같은 테이블의 `develop_deployment_id`에 맞춰 `develop_` 접두사를 씁니다. 이력은 남기지 않습니다([ADR 0031](../adr/0031-dev-deploy-status-summary-in-db.md)과 같은 방식).
- 영향받는 모듈: 배포 플랫폼(읽기·쓰기, `ddl-auto=validate`로 컬럼을 검사). 인증 서버·운영 관리는 이 컬럼을 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0013이 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 기본값 없는 NULL 컬럼 추가라 테이블을 다시 쓰지 않으며, `app`에 아주 짧은 배타 잠금만 걸립니다.

```sql
-- 0014 up: 확인용 주소에서 마지막으로 정상 기동한 release
BEGIN;
ALTER TABLE "app" ADD COLUMN IF NOT EXISTS "develop_healthy_deployment_id" varchar(64);
COMMENT ON COLUMN "app"."develop_healthy_deployment_id" IS '확인용 주소에서 마지막으로 정상 기동한(Argo CD 반영 성공) release의 배포 ID. 운영 관리 재시작은 이 release로 띄운다. 기록한 적이 없으면 NULL';
COMMIT;
```

## down

이 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 버전이 떠 있으면 기동 검사가 실패합니다).

- **되돌릴 수 없는 부분**: 마지막으로 정상 기동한 release 기록이 지워집니다. 다시 적용하면 비어 있는 채로 시작하고, 다음 확인용 배포가 성공할 때 다시 채워집니다.

```sql
BEGIN;
ALTER TABLE "app" DROP COLUMN IF EXISTS "develop_healthy_deployment_id";
COMMIT;
```

## 적용 후 확인

```sql
-- develop_healthy_deployment_id | character varying | 64 | YES
SELECT column_name, data_type, character_maximum_length, is_nullable
FROM information_schema.columns
WHERE table_name = 'app' AND column_name = 'develop_healthy_deployment_id';
```

## 운영 적용 상태

✅ 2026-11-02 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`). S15P31A406-398 릴리스 전에 적용했고, 적용 뒤 `information_schema.columns`에서 `develop_healthy_deployment_id`(varchar 64, NULL 허용)를 확인했습니다. 기존 행은 채우지 않았습니다.
