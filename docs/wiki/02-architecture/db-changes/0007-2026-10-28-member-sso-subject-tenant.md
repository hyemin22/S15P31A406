# 0007. 회원 식별자에 Entra 테넌트 ID 붙이기(데이터 변경)

- 날짜: 2026-10-28
- 담당자: 정예준 (yejun614)
- 관련 티켓: S15P31A406-360(회사·개발용 Entra 동시 OIDC 로그인)
- 운영 적용 상태: ✅ 적용됨(2026-10-29 `db-init.sh --seed`, 회원 7명 모두 `<tid>:<oid>`로 바뀐 것 확인). 운영 릴리스(master a6154b76) 뒤 적용했습니다. 사용자 결정으로 「적용 전 확인」(objectId 대조)은 하지 않았습니다.

## 무엇이 왜 바뀌나

**스키마는 바뀌지 않습니다.** 테이블·컬럼·열거형·인덱스·제약은 그대로이고, `member.sso_subject`의 **값 형식**만 바꾸는 데이터 변경입니다. 그래서 [`common/db/schema.sql`](../../../../common/db/schema.sql)과 [ERD](../erd.md)는 고치지 않습니다.

| 종류 | 대상 | 이전 | 이후 |
| --- | --- | --- | --- |
| 데이터 | `member.sso_subject` | `<oid>` (SAML subject, 개발용 Entra의 objectId) | `<tid>:<oid>` (소문자) |

- 인증 서버가 회사 Entra(`entra-corp`)와 개발용 Entra(`entra-dev`) 두 테넌트로 로그인을 받습니다. `oid`는 테넌트마다 따로 매겨지므로 회원 식별자에 테넌트 ID(`tid`)를 붙여 겹치지 않게 합니다. 새 인증 서버는 `<tid>:<oid>`로만 회원을 찾고 만듭니다([ADR 0037](../adr/0037-entra-oidc-login.md)).
- 운영 회원 7명은 모두 개발용 Entra(SAML) 계정입니다(2026-10-28 사용자 확인). 값은 모두 GUID 형식이고, SAML subject 클레임이 개발용 Entra의 objectId였다고 봅니다. 그래서 `:`가 없는 모든 행 앞에 **개발용 테넌트 ID**를 붙입니다. 적용 전에 관리자 한 명의 objectId로 이 가정을 확인합니다(아래 「적용 전 확인」).
- 이메일·이름으로 회원을 합치지 않습니다. 같은 사람이 회사 계정으로 로그인하면 새 회원이 되고, 역할도 따로 줍니다.
- 영향받는 모듈: 인증 서버(로그인 시 회원 조회·생성). 배포 플랫폼·운영 관리는 `sso_subject`를 읽지 않습니다. 로그인한 세션(Redis)은 `member_id`로 이어지므로 적용해도 로그아웃되지 않습니다.
- 테넌트 ID는 저장소에 적지 않습니다. 실행할 때 psql 변수 `dev_tid`로 넘깁니다. 변수를 넘기지 않으면 `:'dev_tid'`가 그대로 남아 SQL 오류로 멈춥니다(`ON_ERROR_STOP`).

## 적용 전 확인

1. **개발용 테넌트 ID**: [Microsoft Entra 관리 센터](https://entra.microsoft.com) → 개발용 테넌트로 전환 → **개요**의 「테넌트 ID」. 운영 SSM `auth/oidc/dev/issuer-uri`의 `https://login.microsoftonline.com/<여기>/v2.0`과 같은 값이어야 합니다.
2. **관리자 본인의 objectId**: 같은 관리 센터 → **사용자** → 본인 → **개요**의 「개체 ID(Object ID)」.
3. DB 값과 대조합니다. 값을 화면에 내지 않고 같은지만 봅니다. 아래 SQL의 `<본인 이메일>`, `<개체 ID>`를 채운 파일을 저장소 밖(`/tmp`)에 만들고, [운영 수동 적용 절차](README.md#운영-수동-적용-절차)처럼 `db-init.sh --seed`로 실행합니다(바꾸는 것은 없습니다).

   ```sql
   -- 기대: 1행, matches = t, already_migrated = f
   SELECT member_id, role,
          lower(sso_subject) = lower('<개체 ID>') AS matches,
          sso_subject ~ ':' AS already_migrated
   FROM member WHERE email = '<본인 이메일>';
   -- 기대: total = 7, without_tenant = 7, not_guid = 0, not_lowercase = 0
   SELECT count(*) AS total,
          count(*) FILTER (WHERE sso_subject !~ ':') AS without_tenant,
          count(*) FILTER (WHERE sso_subject !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$') AS not_guid,
          count(*) FILTER (WHERE sso_subject <> lower(sso_subject)) AS not_lowercase
   FROM member;
   ```

   `matches`가 `f`면 SAML subject가 objectId가 아니었다는 뜻입니다. 적용하지 말고 담당자와 다시 정합니다. `not_lowercase`가 0이 아니면 down으로 대소문자를 되살릴 수 없으니 실행 전 `SELECT member_id, sso_subject FROM member`를 따로 백업합니다.

## up

`:`가 없는(테넌트가 붙지 않은) 모든 회원 앞에 개발용 테넌트 ID를 붙입니다. 이미 붙은 행은 건드리지 않으므로 다시 실행해도 같은 결과입니다. 테넌트 ID가 GUID 형식이 아니면 아무 행도 바꾸지 않습니다. 회원 7명이라 잠금은 짧습니다.

```sql
-- 0007 up: member.sso_subject = <tid>:<oid> (psql -v dev_tid=<개발용 테넌트 ID>)
BEGIN;
UPDATE "member"
SET "sso_subject" = lower(:'dev_tid') || ':' || lower("sso_subject")
WHERE "sso_subject" !~ ':'
  AND :'dev_tid' ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$';
COMMIT;
```

`db-init.sh --seed`는 psql 옵션을 따로 받지 않으므로, 꺼낸 SQL 파일 맨 앞에 변수 정의를 붙여 넘깁니다. 테넌트 ID는 셸 기록에 남지 않게 입력받고, 파일은 실행 뒤 지웁니다.

```sh
read -rp '개발용 테넌트 ID: ' DEV_TID
{ printf "\\set dev_tid '%s'\n" "$DEV_TID"
  awk '/^## up/{f=1} f&&/^```sql/{p=1;next} p&&/^```/{exit} p' docs/wiki/02-architecture/db-changes/0007-2026-10-28-member-sso-subject-tenant.md
} > /tmp/0007-up.sql; unset DEV_TID
bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed /tmp/0007-up.sql        # 대상 확인만
bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed /tmp/0007-up.sql --yes  # 승인 뒤 실행
rm /tmp/0007-up.sql
```

로컬 DB(루트 compose)는 `docker compose exec -T postgres psql -U gscode -d gscode -v ON_ERROR_STOP=1 -v dev_tid=<개발용 테넌트 ID> < /tmp/0007-up.sql`처럼 `-v`로 넘깁니다(이때는 파일 맨 앞의 `\set` 줄이 필요 없습니다).

## down

up을 되돌려 테넌트 ID를 뗍니다. 이 버전을 쓰는 인증 서버를 이전 버전(SAML 또는 S15P31A406-314의 단일 OIDC)으로 되돌린 뒤 실행합니다. 같은 `dev_tid` 변수가 필요합니다.

- **되돌릴 수 없는 부분**: up에서 소문자로 맞춘 값은 원래 대소문자로 되돌아가지 않습니다(적용 전 확인에서 `not_lowercase = 0`이면 손실이 없습니다).
- up 뒤에 회사 Entra(`entra-corp`)나 다른 테넌트로 새로 생긴 회원은 테넌트가 달라 그대로 남습니다. 이전 버전 인증 서버는 그 회원을 찾지 못하므로 필요하면 비활성화합니다.
- up 뒤에 새 인증 서버로 처음 로그인해 생긴 개발용 회원도 테넌트를 떼어 이전 형식(`<oid>`)이 됩니다.

```sql
-- 0007 down (psql -v dev_tid=<개발용 테넌트 ID>)
BEGIN;
UPDATE "member"
SET "sso_subject" = substr("sso_subject", length(:'dev_tid') + 2)
WHERE "sso_subject" LIKE lower(:'dev_tid') || ':%';
COMMIT;
```

## 적용 후 확인

```sql
-- 기대: without_tenant = 0, dev_tenant = 7(적용 직후). 관리자 본인 행은 matches = t
SELECT count(*) FILTER (WHERE sso_subject !~ ':') AS without_tenant,
       count(*) FILTER (WHERE sso_subject LIKE lower('<개발용 테넌트 ID>') || ':%') AS dev_tenant
FROM member;
SELECT member_id, sso_subject = lower('<개발용 테넌트 ID>') || ':' || lower('<개체 ID>') AS matches
FROM member WHERE email = '<본인 이메일>';
```

그다음 운영 포털에서 「개발용 계정으로 로그인」으로 로그인해 본인 역할(관리자)이 그대로인지, 내 정보의 로그인 방식이 「Microsoft 개발용 계정」인지 봅니다.

## 운영 적용 상태

- **📅 계획(미적용)**: S15P31A406-360 인증 서버 릴리스와 **같은 작업 시간에** 적용합니다. 순서는 ① Entra 앱 Redirect URI 등록 ② SSM `auth/oidc/dev/*` 값 등록 ③ 위 「적용 전 확인」 ④ 이 up 적용 ⑤ 곧바로 플랫폼 릴리스(Argo CD 동기화)입니다.
- **순서가 중요한 이유**: 새 인증 서버는 `<tid>:<oid>`로만 회원을 찾습니다. up 없이 릴리스하면 기존 회원이 로그인할 때 같은 사번의 새 회원을 만들려다 `uk_member_employee_no`에 걸려 로그인이 실패합니다(역할도 이어지지 않습니다). 반대로 up만 하고 릴리스하지 않으면 지금 운영 중인 SAML 인증 서버가 `<oid>`로 찾다가 같은 이유로 실패합니다. 그래서 ④와 ⑤ 사이를 짧게 두고, 그사이에는 이미 로그인한 세션만 쓸 수 있습니다. 릴리스를 되돌리면 down도 함께 실행합니다.
