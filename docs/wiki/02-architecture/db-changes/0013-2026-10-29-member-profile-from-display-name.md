# 0013. OIDC 표시 이름에서 회원 이름·사번·부서 저장

- 날짜: 2026-10-29
- 담당자: 유정균 (ujklove1217)
- 관련 티켓: S15P31A406-316
- 운영 적용 상태: ✅ 적용됨(2026-10-30 `db-init.sh --seed`, 0012 다음)

## 무엇이 왜 바뀌나

회사·개발용 OIDC의 검증된 `name`은 `이름(사번)/부서` 형식입니다. 별도 사번·부서 클레임 없이 이를 파싱하여 `member.name`, `employee_no`, `department`에 저장합니다. 개발용 Entra 표시 이름은 `이름(SSAFY 학번)/SSAFY 프로젝트`로 사람이 설정합니다. 실제 이름·학번·사번은 문서나 저장소에 기록하지 않습니다.

| 객체 | 변경 |
| --- | --- |
| `member.employee_no` | 삭제하지 않고 유지. VARCHAR(50), 이전 회원 호환을 위해 NULL 허용 |
| `member.department` | VARCHAR(100), NULL 허용 컬럼 추가 |
| `uk_member_employee_no` | 전역 고유 인덱스 제거. 사번은 회원 식별·자동 병합에 사용하지 않음 |
| `member.sso_subject` 및 고유 인덱스 | `<tid>:<oid>` 식별 유지 |
| 회원 ID·역할·상태·회원 참조 FK | 변경 없음 |

기존 사번 값과 이름을 SQL로 추정·삭제하지 않습니다. 기존 회원의 부서는 재로그인 전까지 NULL이며, 같은 `sso_subject`로 재로그인하면 검증된 표시 이름에서 이름·사번·부서를 갱신합니다. 새 OIDC 로그인은 세 값이 모두 있어야 합니다. 형식·길이 오류는 회원·세션을 생성하기 전에 거절하며, 토큰·클레임 실제 값은 로그에 남기지 않습니다.

영향: 인증 서버의 회원 생성·갱신·본인/관리자 조회·검색, 운영 관리의 회원 엔티티·검색·담당자 응답·부서 필터, 포털과 운영 관리 화면입니다. 사번·부서가 NULL인 이전 회원도 기존 조회와 권한 검사는 유지합니다.

## 적용 전 준비

1. `member`의 스키마와 데이터를 승인된 저장소에 백업합니다. 저장소·Jira·로그에 회원 데이터를 올리지 않습니다.
2. 0012까지 적용한 DB에 아래 up SQL을 먼저 적용한 뒤 새 인증·운영·배포 버전을 릴리스합니다. 기존 사번 컬럼은 유지하므로 이전 서버도 컬럼 부재로 실패하지 않습니다. 다만 구버전 인증 서버에는 별도 사번 클레임 요구가 남아 있으므로 전환 중 로그인 점검 시간을 정합니다.
3. 개발용 Entra의 사용자 표시 이름을 위 형식으로 맞추고 다시 로그인합니다. 앱이 SSAFY 부서나 학번을 임의로 보충하지 않습니다.

## up

```sql
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE public.member ADD COLUMN IF NOT EXISTS employee_no varchar(50);
ALTER TABLE public.member ALTER COLUMN employee_no DROP NOT NULL;
ALTER TABLE public.member ADD COLUMN IF NOT EXISTS department varchar(100);
DROP INDEX IF EXISTS public.uk_member_employee_no;
COMMENT ON COLUMN public.member.employee_no IS '표시 이름에서 파싱한 사번(개발용 계정은 SSAFY 학번)';
COMMENT ON COLUMN public.member.department IS '표시 이름에서 파싱한 부서';
COMMIT;
```

## down

새 코드에서 회원을 갱신한 뒤에는 이름·사번 값이 이전 값과 다를 수 있습니다. 이전 원문이 필요하면 승인된 백업에서 복원합니다. NULL 사번이나 같은 사번을 가진 여러 회원이 있으면 아래 SQL은 제약 복원 단계에서 실패하여 전체 롤백됩니다. 임의 사번을 만들어 통과시키거나 회원을 합치지 않습니다. 새 부서 정보를 보존할 필요가 있으면 down 전에 별도로 백업합니다. down은 새 버전 서버를 멈춘 점검 시간에 적용하고 이전 서버로 되돌립니다.

```sql
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE public.member DROP COLUMN IF EXISTS department;
ALTER TABLE public.member ALTER COLUMN employee_no SET NOT NULL;
COMMENT ON COLUMN public.member.employee_no IS '사번';
CREATE UNIQUE INDEX IF NOT EXISTS uk_member_employee_no ON public.member (employee_no);
COMMIT;
```

## 검증

- PostgreSQL 16에서 이전 원본 + up과 새 공통 원본의 schema-only dump를 비교합니다.
- 기존 회원 ID·역할·SSO 식별자·사번 값을 유지하고, 새 부서는 NULL로 추가되는지 확인합니다.
- up·down 왕복 및 up 재실행, 두 테넌트에서 같은 사번을 저장할 수 있는지 확인합니다.
- 파싱 정상·잘못된 형식·길이 초과·학번 앞자리 0 보존·기존 회원 갱신과 권한 유지·검색 및 담당자 API를 합성 데이터로 검사합니다.

## 운영 적용 상태

✅ 2026-10-30 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`). 적용 전 `member` 표를 클러스터 안에서 `pg_dump -Fc`로 떠서 운영 관리 S3 버킷(`backup/manual/db-change-0013/`, SSE)에만 두었습니다. 로컬·저장소에는 남기지 않았습니다. 적용 뒤 `department`(varchar 100)·`employee_no`(varchar 50)가 NULL 허용이고 `uk_member_employee_no`가 없는 것을 확인했습니다. 참고: 릴리스(!313·!317)가 이 버전보다 먼저 운영에 올라가 새 운영 관리 백엔드가 `missing column [department]`로 기동하지 못했고(이전 pod가 계속 응답), 적용 직후 정상 기동했습니다. 적용 전 임시 PostgreSQL 16에서 develop 원본 스키마에 up을 다시 실행해 확인했습니다.
