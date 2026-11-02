# 0017. 공개 요청의 공개 범위(`publish_request.access_company_wide`, `publish_request_access_department`, `publish_request_access_member`)

- 날짜: 2026-11-02
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-418(공개 요청에서 공개 범위 고르기)
- 운영 적용 상태: ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0016 다음)

## 무엇이 왜 바뀌나

지금까지 공개된 앱의 운영 주소는 로그인한 사내 사용자 모두에게 열렸습니다(S15P31A406-239). 현업자가 공개 요청(DEP-02)을 보낼 때 공개 범위를 사내 전체·부서·사용자 중에서 여러 개 골라, 운영 주소는 승인된 요청에서 고른 대상만 열게 합니다. 공개 요청마다 새로 고르므로 범위는 요청 행에 붙여 둡니다.

| 종류 | 객체 |
| --- | --- |
| 컬럼 | `publish_request.access_company_wide boolean NOT NULL DEFAULT true` |
| 테이블 | `publish_request_access_department(publish_request_id, department)`, PK 둘, FK `fk_prad_request` → `publish_request` |
| 테이블 | `publish_request_access_member(publish_request_id, member_id)`, PK 둘, FK `fk_pram_request` → `publish_request`, `fk_pram_member` → `member` |
| 인덱스 | `ix_publish_request_access_member_member_id` |

- **유효 공개 범위**: 앱의 `status = 'APPROVED'` 공개 요청 중 가장 최근 것(`closed_at DESC, publish_request_id DESC`)의 범위입니다. 승인된 요청이 없으면 사내 전체입니다.
- **기존 행**: 이 변경 전 요청은 기본값 `true`(사내 전체)이고 부서·사용자 행이 없으므로, 이미 공개된 앱은 지금처럼 사내 전체에 열립니다. 새 요청은 배포 플랫폼이 값을 직접 적습니다.
- **부서**는 따로 표가 없어 `member.department`(표시 이름에서 파싱한 부서, 0013) 값을 그대로 적습니다. 그래서 부서 쪽에는 FK가 없습니다.
- 승인자·관리자·앱 담당 현업자는 범위와 상관없이 열고, 확인용(dev) 주소는 범위를 쓰지 않습니다. 범위가 바뀌는 때는 승인(APPROVED)뿐이고, 승인은 이미 같은 트랜잭션에서 `pg_notify('gscode_access_changed', 'apps')`로 인증 서버 앱 캐시를 무효화하므로 트리거는 더하지 않습니다.
- 영향받는 모듈: 배포 플랫폼(공개 요청 저장·조회, `ddl-auto=validate`로 검사), 인증 서버(운영 주소 접근 판정에서 읽기). 운영 관리는 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0016이 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 상수 기본값이 있는 컬럼 추가는 PostgreSQL 11부터 테이블을 다시 쓰지 않으므로 `publish_request`에 아주 짧은 배타 잠금만 걸립니다.

```sql
-- 0017 up: 공개 요청의 공개 범위
BEGIN;
ALTER TABLE "publish_request" ADD COLUMN IF NOT EXISTS "access_company_wide" boolean NOT NULL DEFAULT true;
COMMENT ON COLUMN "publish_request"."access_company_wide" IS '공개 범위: 사내 전체. 부서·사용자 범위는 publish_request_access_department·publish_request_access_member. 앱의 유효 공개 범위는 가장 최근 APPROVED 요청의 값(없으면 사내 전체)';
CREATE TABLE IF NOT EXISTS "publish_request_access_department" (
  "publish_request_id" bigint NOT NULL,
  "department" varchar(100) NOT NULL,
  PRIMARY KEY ("publish_request_id", "department"),
  CONSTRAINT "fk_prad_request" FOREIGN KEY ("publish_request_id") REFERENCES "publish_request" ("publish_request_id")
);
COMMENT ON TABLE "publish_request_access_department" IS '공개 요청 심사 - 공개 범위 부서 (매핑 테이블)';
COMMENT ON COLUMN "publish_request_access_department"."publish_request_id" IS '공개 요청 ID';
COMMENT ON COLUMN "publish_request_access_department"."department" IS '운영 주소를 열 부서(member.department 값)';
CREATE TABLE IF NOT EXISTS "publish_request_access_member" (
  "publish_request_id" bigint NOT NULL,
  "member_id" bigint NOT NULL,
  PRIMARY KEY ("publish_request_id", "member_id"),
  CONSTRAINT "fk_pram_request" FOREIGN KEY ("publish_request_id") REFERENCES "publish_request" ("publish_request_id"),
  CONSTRAINT "fk_pram_member" FOREIGN KEY ("member_id") REFERENCES "member" ("member_id")
);
COMMENT ON TABLE "publish_request_access_member" IS '공개 요청 심사 - 공개 범위 사용자 (매핑 테이블)';
COMMENT ON COLUMN "publish_request_access_member"."publish_request_id" IS '공개 요청 ID';
COMMENT ON COLUMN "publish_request_access_member"."member_id" IS '운영 주소를 열 회원 ID';
CREATE INDEX IF NOT EXISTS "ix_publish_request_access_member_member_id" ON "publish_request_access_member" ("member_id");
COMMIT;
```

## down

이 객체를 쓰는 배포 플랫폼·인증 서버를 이전 버전으로 되돌린 뒤 실행합니다(새 배포 플랫폼이 떠 있으면 기동 검사가 실패하고, 새 인증 서버는 운영 주소 판정에서 오류가 납니다).

- **되돌릴 수 없는 부분**: 공개 요청마다 고른 공개 범위가 지워집니다. 이전 버전은 공개된 앱을 모두 사내 전체에 엽니다. 다시 적용하면 기존 요청은 모두 사내 전체로 시작합니다.

```sql
BEGIN;
DROP TABLE IF EXISTS "publish_request_access_member";
DROP TABLE IF EXISTS "publish_request_access_department";
ALTER TABLE "publish_request" DROP COLUMN IF EXISTS "access_company_wide";
COMMIT;
```

## 적용 후 확인

```sql
-- access_company_wide | boolean | NO | true
SELECT column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'publish_request' AND column_name = 'access_company_wide';

-- fk_pram_member, fk_pram_request, fk_prad_request
SELECT conname FROM pg_constraint
WHERE conrelid IN ('publish_request_access_department'::regclass, 'publish_request_access_member'::regclass) AND contype = 'f'
ORDER BY conname;

-- 기존 요청은 모두 사내 전체(f 개수 0)
SELECT access_company_wide, count(*) FROM publish_request GROUP BY access_company_wide;
```

## 운영 적용 상태

✅ 2026-11-02 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`, 0016 다음). 적용 뒤 `publish_request.access_company_wide`(boolean, 기본 true, NOT NULL)와 `publish_request_access_department`·`publish_request_access_member`가 있고, 기존 공개 요청 14건이 모두 사내 전체인 것을 확인했습니다.
