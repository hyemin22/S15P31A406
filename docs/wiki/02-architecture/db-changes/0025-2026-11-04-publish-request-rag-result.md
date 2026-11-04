# 0025. 공개 요청의 AI 보안 검토 의견(`publish_request.rag_result`)

- 날짜: 2026-11-04
- 담당자: 강민수 (minsu42)
- 관련 티켓: S15P31A406-447(거버넌스 RAG 판정 LLM 연결, 보안 검토를 참고 의견으로 전환)
- 운영 적용 상태: 📅 계획(이 컬럼을 쓰는 배포 플랫폼을 릴리스하기 전에, 0024 다음)

## 무엇이 왜 바뀌나

거버넌스 RAG의 공개 요청 보안 검토를 「FAIL이면 공개 요청을 받지 않는 관문」에서 「승인자와 사용자에게 보여 주는 참고 의견」으로 바꿉니다([ADR 0046](../adr/0046-governance-rag-advisory-review-openai-compatible-llm.md)). 검토는 공개 요청을 저장한 뒤 따로 돌므로, 결과를 공개 요청에 이어 저장할 곳이 필요합니다.

| 종류 | 객체 |
| --- | --- |
| 컬럼 | `publish_request.rag_result`(jsonb, NULL 허용) |

- **값의 모양**: `status`(`REVIEWING`·`DONE`·`UNAVAILABLE`), `model`, `startedAt`, `completedAt`, `reason`(검토하지 못한 사유), `items`(기획서의 기능별 `featureId`·`featureName`·`opinion`). `opinion`은 `finding`·`suggestion`·`citations`(문서 제목·섹션·출처)이고, 회사 보안 문서를 근거로 한 의견이 없으면 `null`입니다. 판정 값(PASS·FAIL)은 두지 않습니다.
- **NULL**: RAG가 꺼진 서버에서 받은 요청이거나 이 컬럼이 생기기 전 요청입니다.
- **jsonb로 둔 이유**: 검토 결과는 한 요청에 한 번 쓰고 통째로 읽기만 합니다. 기능별로 조회하거나 집계하지 않으므로 테이블을 나누지 않습니다.
- **엔티티에 매핑하지 않음**: 배포 플랫폼은 이 컬럼만 JDBC로 읽고 씁니다. 승인자가 판정을 저장할 때 Hibernate가 행 전체를 다시 쓰면서 백그라운드에서 저장한 검토 결과를 덮어쓰지 않게 하기 위해서입니다.
- **저장하지 않는 것**: 기획서(`PLAN.md`) 원문은 저장하지 않습니다. 원문은 사용자 저장소의 커밋에 있습니다.
- 영향받는 모듈: 배포 플랫폼(DEP-02 쓰기, DEP-14·APR-02 읽기). 인증 서버·운영 관리는 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전과 같은지 확인합니다.

## up

0024가 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 기본값 없는 NULL 허용 컬럼을 더하는 것이라 테이블을 다시 쓰지 않고, 짧은 `ACCESS EXCLUSIVE` 잠금만 걸립니다.

```sql
-- 0025 up: 공개 요청의 AI 보안 검토 의견
BEGIN;
ALTER TABLE "publish_request" ADD COLUMN IF NOT EXISTS "rag_result" jsonb;
COMMENT ON COLUMN "publish_request"."rag_result" IS 'AI 보안 검토 의견(ADR 0046). 공개를 막지 않는 참고 자료. status(REVIEWING·DONE·UNAVAILABLE), model, startedAt, completedAt, reason(검토하지 못한 사유), items(기획서의 기능별 featureId·featureName·opinion. opinion은 finding·suggestion·citations이고 의견이 없으면 null). 요청을 저장한 뒤 배포 플랫폼이 따로 채운다. RAG가 꺼진 서버의 요청은 NULL';
COMMIT;
```

## down

이 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 배포 플랫폼이 떠 있으면 공개 요청 상세·승인 상세 API가 오류를 냅니다).

- **되돌릴 수 없는 부분**: 저장된 검토 의견이 모두 지워집니다. 공개 요청 자체는 그대로입니다. 필요하면 down 전에 `publish_request_id`와 이 컬럼을 내보내 둡니다.

```sql
BEGIN;
ALTER TABLE "publish_request" DROP COLUMN IF EXISTS "rag_result";
COMMIT;
```

## 적용 후 확인

```sql
-- rag_result | jsonb | YES
SELECT column_name, data_type, is_nullable FROM information_schema.columns
WHERE table_name = 'publish_request' AND column_name = 'rag_result';
```

## 운영 적용 상태

📅 계획: 이 컬럼을 쓰는 배포 플랫폼을 릴리스하기 전에 사람이 승인을 받아 위 up을 수동으로 적용합니다(0024 다음). RAG를 끈 서버(`RAG_ENABLED=false`)도 공개 요청 상세를 읽을 때 이 컬럼을 조회하므로, RAG를 켜는지와 관계없이 먼저 적용해야 합니다.
