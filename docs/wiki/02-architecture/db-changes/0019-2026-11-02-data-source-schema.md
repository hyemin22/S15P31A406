# 0019. 데이터 소스의 데이터 모양과 오브젝트 스토리지 경로(`data_source.data_schema`, `data_source.data_schema_format`, `data_source.key` 길이)

- 날짜: 2026-11-02
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-426(데이터 소스 스키마를 AI 에이전트에 제공)
- 운영 적용 상태: ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0018 다음)

## 무엇이 왜 바뀌나

AI 에이전트가 데이터 소스를 쓰는 앱을 만들 때 컬럼 이름·타입을 추측하지 않도록, 관리자가 운영 관리 화면에서 데이터의 모양(스키마)을 직접 적어 두고 배포 플랫폼 API·MCP로 돌려줍니다. 형식은 정하지 않고 JSON Schema·XSD·Avro 등 원문을 그대로 받으며, 형식 표시를 함께 둡니다. 오브젝트 스토리지는 버킷 전체뿐 아니라 폴더·파일 단위로도 등록하도록 `key`에 경로를 허용합니다.

| 종류 | 객체 |
| --- | --- |
| 열거형 | `data_schema_format`: `JSON_SCHEMA`, `XSD`, `AVRO`, `OTHER` |
| 컬럼 | `data_source.data_schema text NULL`(원문, 1MB 이하는 API가 확인), `data_source.data_schema_format data_schema_format NULL` |
| 제약 | `ck_data_source_data_schema`: 두 컬럼이 함께 있거나 함께 없음 |
| 컬럼 길이 | `data_source.key` `varchar(255)` → `varchar(1100)`(버킷 63자 + `/` + S3 객체 키 1024바이트) |

- **형식 판별**: 저장할 때 배포 플랫폼이 원문을 보고 정합니다. JSON이고 `$schema`가 있으면 `JSON_SCHEMA`, XML Schema(`<xs:schema` 또는 `http://www.w3.org/2001/XMLSchema` 네임스페이스)면 `XSD`, `type: record`와 `fields`가 있는 JSON이면 `AVRO`, 그 밖은 `OTHER`입니다. 관리자가 화면에서 바꿀 수 있습니다.
- **검증**: 문서 형식만 봅니다. `JSON_SCHEMA`·`AVRO`는 올바른 JSON, `XSD`는 올바른 XML(DTD·외부 엔티티 차단)이어야 합니다. 메타스키마는 검사하지 않습니다.
- **오브젝트 스토리지 `key`**: 버킷(`gscode-report-bucket`), 폴더(`gscode-report-bucket/news/`, 끝 `/`는 그 아래 전체), 파일(`gscode-report-bucket/news/2026/refining.xml`). 버킷 이름 규칙과 경로 규칙은 API가 확인하고, 다른 종류의 `key`는 지금처럼 255자까지만 받습니다. `key`는 아직 앱 S3 권한 부여에 쓰지 않으므로 권한 범위는 바뀌지 않습니다.
- **기존 행**: 두 컬럼이 `NULL`이라 제약을 만족합니다. 기존 `key`는 모두 255자 이하라 그대로입니다.
- 영향받는 모듈: 배포 플랫폼(데이터 소스 등록·수정·조회, `ddl-auto=validate`로 검사). 운영 관리 백엔드와 인증 서버는 새 컬럼을 읽지 않습니다(운영 관리 화면은 배포 플랫폼 API를 부릅니다).

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고(`\restrict` 난수 줄 제외), up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0018이 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. `varchar` 길이를 늘리는 것과 기본값 없는 컬럼 추가는 테이블을 다시 쓰지 않으므로 `data_source`에 아주 짧은 배타 잠금만 걸립니다. 제약 추가는 기존 행을 한 번 훑지만 데이터 소스는 몇십 행입니다.

```sql
-- 0019 up: 데이터 소스 스키마와 오브젝트 스토리지 경로
BEGIN;
DO $$ BEGIN
  CREATE TYPE "data_schema_format" AS ENUM ('JSON_SCHEMA', 'XSD', 'AVRO', 'OTHER');
EXCEPTION WHEN duplicate_object THEN NULL; END $$;
-- varchar 길이를 늘리는 것은 테이블을 다시 쓰지 않습니다(카탈로그만 바뀜).
ALTER TABLE "data_source" ALTER COLUMN "key" TYPE varchar(1100);
ALTER TABLE "data_source" ADD COLUMN IF NOT EXISTS "data_schema" text;
ALTER TABLE "data_source" ADD COLUMN IF NOT EXISTS "data_schema_format" "data_schema_format";
ALTER TABLE "data_source" DROP CONSTRAINT IF EXISTS "ck_data_source_data_schema";
ALTER TABLE "data_source" ADD CONSTRAINT "ck_data_source_data_schema" CHECK (("data_schema" IS NULL) = ("data_schema_format" IS NULL));
COMMENT ON COLUMN "data_source"."key" IS '테이블명/버킷·경로. 오브젝트 스토리지는 버킷(gscode-report-bucket), 폴더(버킷/news/, 끝 /는 그 아래 전체), 파일(버킷/news/2026/a.xml)';
COMMENT ON COLUMN "data_source"."data_schema" IS '데이터 모양 원문(JSON Schema·XSD·Avro 등, 관리자 입력, 1MB 이하). AI 에이전트가 타입·파서를 만들 때 읽는다';
COMMENT ON COLUMN "data_source"."data_schema_format" IS '데이터 모양 원문의 형식. data_schema와 함께 있거나 함께 없다';
COMMIT;
```

## down

새 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 배포 플랫폼이 떠 있으면 기동 검사가 실패합니다).

- **되돌릴 수 없는 부분**: 관리자가 적은 데이터 모양 원문과 형식이 지워집니다. 255자보다 긴 오브젝트 스토리지 경로가 있으면 `key` 길이를 줄이는 문장이 실패하므로, 먼저 그 행을 고치거나 지웁니다(아래 확인 쿼리).

```sql
-- 먼저 확인: 0이어야 합니다.
-- SELECT count(*) FROM data_source WHERE length(key) > 255;
BEGIN;
ALTER TABLE "data_source" DROP CONSTRAINT IF EXISTS "ck_data_source_data_schema";
ALTER TABLE "data_source" DROP COLUMN IF EXISTS "data_schema_format";
ALTER TABLE "data_source" DROP COLUMN IF EXISTS "data_schema";
DROP TYPE IF EXISTS "data_schema_format";
-- 255자보다 긴 경로가 있으면 여기서 실패합니다. 먼저 그 행을 고치거나 지웁니다.
ALTER TABLE "data_source" ALTER COLUMN "key" TYPE varchar(255);
COMMENT ON COLUMN "data_source"."key" IS '테이블명/버킷';
COMMIT;
```

## 적용 후 확인

```sql
-- key | character varying | 1100, data_schema | text, data_schema_format | USER-DEFINED
SELECT column_name, data_type, character_maximum_length
FROM information_schema.columns
WHERE table_name = 'data_source' AND column_name IN ('key', 'data_schema', 'data_schema_format')
ORDER BY column_name;

-- JSON_SCHEMA, XSD, AVRO, OTHER
SELECT unnest(enum_range(NULL::data_schema_format));

-- ck_data_source_data_schema
SELECT conname FROM pg_constraint WHERE conrelid = 'data_source'::regclass AND contype = 'c' ORDER BY conname;
```

## 운영 적용 상태

✅ 2026-11-02 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`, 0018 다음). 열거형 `data_schema_format`(JSON_SCHEMA·XSD·AVRO·OTHER), `data_source.data_schema`·`data_schema_format`, `key` varchar(1100)을 확인했습니다.
