-- 로컬 개발용 시드 데이터. compose.yaml이 컨테이너를 처음 만들 때 schema.sql 다음에 실행합니다.
-- 모두 지어낸 값입니다. 실제 사내 데이터·계정·주소를 넣지 않습니다.
-- 회원 ID 1은 local 프로필에서 X-Member-Id 헤더로 쓸 수 있습니다.

INSERT INTO "member" ("name", "sso_subject", "employee_no", "email", "role")
VALUES ('로컬 개발자', 'local-developer', 'LOCAL-0001', 'developer@example.com', 'DEVELOPER'),
       ('로컬 승인자', 'local-reviewer', 'LOCAL-0002', 'reviewer@example.com', 'REVIEWER');

-- 표준 템플릿(S15P31A406-34)이 준비되기 전까지 쓰는 개발용 템플릿입니다.
INSERT INTO "template" ("name", "description", "repo_url")
VALUES ('frontend', '차트·표 조회 화면 (Vue 3 · Nginx)', 'gscode/templates/frontend'),
       ('fullstack', '입력·저장이 있는 업무 앱 (Vue 3 · Spring Boot)', 'gscode/templates/fullstack');

INSERT INTO "data_source" ("target", "key", "permission", "display_name", "description")
VALUES ('ATHENA_TABLE', 'sample_mart.sales_daily', '{READ}', '일별 판매 실적 (예시)', '로컬 개발용 예시 데이터 소스'),
       ('SHARED_RDBMS', NULL, '{PRIVATE_APP_TABLE}', '앱 전용 테이블 (예시)', '공용 DB에 앱 전용 테이블을 만드는 권한');
