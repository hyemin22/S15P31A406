# 0025. 공개 요청 보안 검사 결과(`publish_request.trivy_result`, `publish_request.rag_result`)

- 날짜: 2026-11-04
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-76(공개 요청 검사 결과 기록과 승인 조건), 설계 S15P31A406-505([ADR 0047](../adr/0047-app-build-lint-trivy-and-publish-review-results.md))
- 운영 적용 상태: ✅ 적용됨(2026-11-04, 정예준, `db-init.sh --seed`, 0024 다음 · 0023은 미적용)

## 무엇이 왜 바뀌나

공개 요청(DEP-02) 때 다시 돌린 Trivy 취약점 검사 결과와 거버넌스 RAG의 기획서(`PLAN.md`) 검사 결과를 공개 요청에 남겨, 승인자가 승인 상세(APR-02)에서 함께 보고 판단하게 합니다([ADR 0047](../adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2·3·5). 공개 요청 하나에 결과는 하나씩이라 별도 테이블 대신 컬럼 두 개(JSONB)를 더합니다.

| 종류 | 객체 |
| --- | --- |
| 컬럼 | `publish_request.trivy_result` JSONB NULL, `publish_request.rag_result` JSONB NULL |
| 주석 | 위 두 컬럼 |

- **`trivy_result`**: 비어 있으면 검사 중입니다. 보안 검사 Job(`gscode-security-scan`)이 HOOK-05로 보낸 결과 중 먼저 온 것을 `status`(`PASS`·`WARN`·`FAIL`·`ERROR`), `scanId`, `summary`, `findings`(최대 200건) 등과 함께 그대로 둡니다. 승인(APR-03)은 `PASS`·`WARN`·`FAIL`일 때만 받습니다.
- **`rag_result`**: RAG가 켜져 있을 때 공개 요청을 저장하면서 남깁니다. `FAIL`이어도 요청을 받고(ERR-RAG-05로 거절하지 않음) 승인자가 판단합니다. RAG가 꺼져 있었으면 비어 있습니다.
- **이 변경 전의 요청**: 두 컬럼이 비어 있습니다. 심사 중인 요청은 검사 중으로 보이고, 승인자가 「보안 검사 다시 하기」(APR-06)로 결과를 받은 뒤 승인합니다. 끝난 요청은 그대로 둡니다.
- **크기**: `findings`를 200건으로 자르고 `error`를 2,000자로 자르므로 한 행이 커지지 않습니다. 인덱스는 더하지 않습니다(요청 ID로만 읽음).
- 영향받는 모듈: 배포 플랫폼(DEP-02 쓰기, HOOK-05·APR-06 쓰기, APR-01·02·DEP-14 읽기). 인증 서버 · 운영 관리는 읽지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전과 같은지 확인합니다.

## up

0024가 적용된 DB에 실행합니다. 다시 실행해도 같은 결과입니다. 기본값 없는 NULL 컬럼을 더하는 것이라 테이블을 다시 쓰지 않고 짧은 잠금만 걸립니다.

```sql
-- 0025 up: 공개 요청 보안 검사 결과
BEGIN;
ALTER TABLE "publish_request" ADD COLUMN IF NOT EXISTS "trivy_result" jsonb;
ALTER TABLE "publish_request" ADD COLUMN IF NOT EXISTS "rag_result" jsonb;
COMMENT ON COLUMN "publish_request"."trivy_result" IS '공개 요청 때 다시 돌린 Trivy 취약점 검사 결과(ADR 0047). NULL이면 검사 중(이 결정 전의 요청 포함). status: PASS·WARN·FAIL·ERROR, scanId, scannedAt, trivyVersion, dbUpdatedAt, summary, findings(최대 200건), buildUrl, error. 먼저 온 결과가 남는다';
COMMENT ON COLUMN "publish_request"."rag_result" IS '공개 요청 때 거버넌스 RAG가 PLAN.md를 검사한 결과(ADR 0047). status: PASS·FAIL, checkedAt, commitSha, features(기능별 판정·설명·수정 제안·근거). NULL이면 RAG가 꺼져 있었거나 이 결정 전의 요청';
COMMIT;
```

## down

이 컬럼을 쓰는 배포 플랫폼을 이전 버전으로 되돌린 뒤 실행합니다(새 배포 플랫폼이 떠 있으면 공개 요청 조회가 오류를 냅니다).

- **되돌릴 수 없는 부분**: 남긴 검사 결과가 모두 지워집니다. 필요하면 down 전에 두 컬럼을 내보내 둡니다.

```sql
BEGIN;
ALTER TABLE "publish_request" DROP COLUMN IF EXISTS "rag_result";
ALTER TABLE "publish_request" DROP COLUMN IF EXISTS "trivy_result";
COMMIT;
```

## 적용 후 확인

```sql
-- rag_result jsonb YES, trivy_result jsonb YES
SELECT column_name, data_type, is_nullable FROM information_schema.columns
WHERE table_name = 'publish_request' AND column_name IN ('trivy_result', 'rag_result') ORDER BY column_name;
```

## 운영 적용 상태

✅ 적용됨: 2026-11-04, 정예준, `infra/k8s/eks/db-init.sh --seed`. 이 컬럼을 쓰는 배포 플랫폼을 릴리스(!443)하기 전에 먼저 적용했습니다. 거버넌스 RAG는 운영에서 꺼 둔 채 릴리스하므로 0023(pgvector, `rag_chunk`)은 적용하지 않았습니다. 이 up은 0023의 객체를 쓰지 않아 0024가 적용된 DB에 바로 적용했습니다. 적용 후 확인 쿼리로 `rag_result`·`trivy_result`가 jsonb, NULL 허용인 것을 확인했습니다.
