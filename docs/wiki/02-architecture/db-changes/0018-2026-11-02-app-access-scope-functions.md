# 0018. 공개 범위 판정 함수(`app_access_publish_request`, `app_access_allowed`)

- 날짜: 2026-11-02
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-424(공개 범위를 앱 스토어·임베딩·MCP에도 적용)
- 운영 적용 상태: ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0017 다음)

## 무엇이 왜 바뀌나

0017로 공개 요청마다 운영 주소의 공개 범위(사내 전체·부서·사용자)를 고르게 했고, 인증 서버가 운영 주소에서 그 범위를 판정합니다(S15P31A406-418). 그런데 앱 스토어 목록·검색·상세·즐겨찾기·썸네일과 MCP 도구는 범위를 보지 않아, 범위 밖 사용자에게도 앱 이름·설명·화면을 찍은 썸네일이 보였습니다. 배포 플랫폼도 같은 규칙으로 숨기도록, 규칙을 공유 DB 함수 두 개에 둡니다. 테이블·컬럼·인덱스·제약은 바뀌지 않습니다.

| 종류 | 객체 |
| --- | --- |
| 함수 | `app_access_publish_request(p_app_id bigint) RETURNS bigint` (STABLE SQL) |
| 함수 | `app_access_allowed(p_app_id bigint, p_member_id bigint) RETURNS boolean` (STABLE SQL) |

- **`app_access_publish_request`**: 앱의 유효 공개 범위를 정하는 공개 요청 ID입니다. 0017의 정의 그대로 `status = 'APPROVED'` 가운데 `closed_at DESC NULLS LAST, publish_request_id DESC`의 첫 행이고, 없으면 `NULL`(사내 전체)입니다. 인증 서버의 앱 조회(`AppAccessRepository`)가 이 함수로 요청을 고르고, 회원 비교는 지금처럼 앱·회원 캐시 값으로 합니다.
- **`app_access_allowed`**: 회원이 앱을 볼 수 있는지입니다. 담당 현업자·승인자(`REVIEWER`)·관리자(`ADMIN`)이거나, 유효 범위가 사내 전체이거나, 회원의 `member.department`·`member_id`가 범위에 있으면 `true`입니다. 앱이나 회원이 없으면 `false`입니다. 인증 서버의 판정(`AppAccessPolicy.authorize`)과 같은 규칙이며, 인증 서버 통합 테스트가 두 결과가 같은지 확인합니다.
- **권한**: 새 함수는 기본(`PUBLIC` EXECUTE)으로 만들고 호출자 권한(SECURITY INVOKER)으로 실행합니다. 함수 안에서 읽는 `app`·`member`·`publish_request`·`publish_request_access_department`·`publish_request_access_member`는 배포 플랫폼·인증 서버 계정이 이미 읽는 테이블이라 권한을 더하지 않습니다.
- 영향받는 모듈: 배포 플랫폼(PROJ-01·02·07·12, FAV-01·02와 같은 MCP 도구), 인증 서버(운영 주소 판정의 요청 고르기). 운영 관리는 쓰지 않습니다.

빈 PostgreSQL 16에 「이전 원본 + 이 up」과 새 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql)을 각각 적용해 `pg_dump --schema-only` 결과가 같고, up 뒤 down을 실행하면 이전 원본과 같음을 확인했습니다. up을 두 번 실행해도 오류 없이 같은 결과입니다.

## up

0017이 적용된 DB에 실행합니다. 함수만 만들므로 테이블 잠금이 없고, 다시 실행해도 같은 결과입니다.

```sql
-- 0018 up: 공개 범위 판정 함수
BEGIN;
-- 앱의 유효 공개 범위를 정하는 공개 요청: 가장 최근에 승인된(APPROVED) 요청. 없으면 NULL이고 사내 전체입니다.
CREATE OR REPLACE FUNCTION "app_access_publish_request"("p_app_id" bigint) RETURNS bigint
LANGUAGE sql STABLE AS $$
  SELECT r.publish_request_id FROM publish_request r
  WHERE r.app_id = p_app_id AND r.status = 'APPROVED'
  ORDER BY r.closed_at DESC NULLS LAST, r.publish_request_id DESC
  LIMIT 1
$$;
-- 회원이 앱을 볼 수 있는지. 담당 현업자·승인자(REVIEWER)·관리자(ADMIN)는 늘 보고, 그 밖에는 유효 공개 범위가
-- 사내 전체이거나 회원의 부서(member.department)·회원 ID가 범위에 있을 때 봅니다. 앱이나 회원이 없으면 false입니다.
CREATE OR REPLACE FUNCTION "app_access_allowed"("p_app_id" bigint, "p_member_id" bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT COALESCE((
    SELECT a.owner_id = m.member_id
        OR m.role IN ('REVIEWER', 'ADMIN')
        OR COALESCE(r.access_company_wide, true)
        OR EXISTS (SELECT 1 FROM publish_request_access_department d
                   WHERE d.publish_request_id = r.publish_request_id AND d.department = m.department)
        OR EXISTS (SELECT 1 FROM publish_request_access_member s
                   WHERE s.publish_request_id = r.publish_request_id AND s.member_id = m.member_id)
    FROM app a
    JOIN member m ON m.member_id = p_member_id
    LEFT JOIN publish_request r ON r.publish_request_id = app_access_publish_request(a.app_id)
    WHERE a.app_id = p_app_id
  ), false)
$$;
COMMIT;
```

## down

이 함수를 쓰는 배포 플랫폼·인증 서버를 이전 버전으로 되돌린 뒤 실행합니다(새 버전이 떠 있으면 앱 목록·상세와 운영 주소 판정이 오류를 냅니다). 데이터는 바뀌지 않습니다.

```sql
BEGIN;
DROP FUNCTION IF EXISTS "app_access_allowed"(bigint, bigint);
DROP FUNCTION IF EXISTS "app_access_publish_request"(bigint);
COMMIT;
```

## 적용 후 확인

```sql
-- app_access_allowed | boolean, app_access_publish_request | bigint
SELECT p.proname, pg_get_function_result(p.oid)
FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
WHERE n.nspname = current_schema() AND p.proname IN ('app_access_publish_request', 'app_access_allowed')
ORDER BY p.proname;

-- 승인된 공개 요청이 있는 운영 중 앱마다 유효 범위 요청 ID와 사내 전체 여부(0017 전 요청은 모두 t)
SELECT a.app_id, a.domain, app_access_publish_request(a.app_id) AS publish_request_id,
       COALESCE(r.access_company_wide, true) AS company_wide
FROM app a LEFT JOIN publish_request r ON r.publish_request_id = app_access_publish_request(a.app_id)
WHERE a.status = 'OPERATING' ORDER BY a.app_id;
```

## 운영 적용 상태

✅ 2026-11-02 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`, 0017 다음). 함수 `app_access_publish_request`·`app_access_allowed`가 생겼고, 운영 중인 앱 5개에 대해 판정이 오류 없이 나오는 것을 확인했습니다.
