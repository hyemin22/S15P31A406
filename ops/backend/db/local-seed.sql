-- 운영 관리 로컬 개발용 시드 데이터입니다. 지어낸 값만 넣고, 실제 사내 데이터·계정·주소를 넣지 않습니다.
-- 앱을 한 번 실행해 DB 컨테이너(공통 스키마 원본으로 테이블을 만듦)를 띄운 뒤, DataGrip 등에서 gscode_ops DB에 한 번 실행합니다. 여러 번 실행해도 중복되지 않습니다.
-- 빈 DB에 실행하면 관리자가 member_id 1, 현업자가 member_id 2입니다.
-- 로컬 모드(JWT 공개키 없음)에서 프론트엔드 .env의 OPS_DEV_MEMBER_ID에 이 번호를 넣으면 그 회원으로 요청합니다.

-- sso_subject는 인증 서버와 같은 <tid>:<oid> 형식입니다(ADR 0037). 지어낸 테넌트라 Entra 로그인은 되지 않습니다.
INSERT INTO "member" ("name", "sso_subject", "employee_no", "email", "role")
VALUES ('로컬 관리자', '00000000-0000-0000-0000-000000000000:00000000-0000-0000-0000-0000000000a1', 'LOCAL-OPS-ADMIN', 'ops-admin@example.com', 'ADMIN'),
       ('로컬 현업자', '00000000-0000-0000-0000-000000000000:00000000-0000-0000-0000-0000000000a2', 'LOCAL-OPS-DEV', 'ops-developer@example.com', 'DEVELOPER')
ON CONFLICT DO NOTHING;

-- 회원 번호 확인
SELECT "member_id", "name", "role" FROM "member" ORDER BY "member_id";
