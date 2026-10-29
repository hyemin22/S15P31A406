-- 로컬 개발용 시드 데이터. compose.yaml이 컨테이너를 처음 만들 때 공통 스키마(common/db/schema.sql) 다음에 실행합니다.
-- 회원과 데이터 소스는 지어낸 값입니다. 실제 사내 데이터·계정·주소를 넣지 않습니다.
-- 회원 ID 1은 local 프로필에서 X-Member-Id 헤더로 쓸 수 있습니다.
-- sso_subject는 인증 서버와 같은 <tid>:<oid> 형식입니다(ADR 0037). 테넌트는 지어낸 값이라 이 회원으로 Entra 로그인은 되지 않습니다.

INSERT INTO "member" ("name", "sso_subject", "employee_no", "email", "role")
VALUES ('로컬 개발자', '00000000-0000-0000-0000-000000000000:00000000-0000-0000-0000-000000000001', 'LOCAL-0001', 'developer@example.com', 'DEVELOPER'),
       ('로컬 승인자', '00000000-0000-0000-0000-000000000000:00000000-0000-0000-0000-000000000002', 'LOCAL-0002', 'reviewer@example.com', 'REVIEWER');

-- 표준 템플릿입니다. 프로젝트를 등록하면 템플릿 저장소를 Fork합니다(PROJ-04, ADR 0018). 운영과 같은 gscode 그룹 저장소입니다.
-- 로컬에서 Fork하려면 .env에 GITLAB_BASE_URL=https://lab.ssafy.com 과 그 저장소를 읽을 수 있는 GITLAB_TOKEN을 넣습니다.
INSERT INTO "template" ("name", "description", "repo_url")
VALUES ('frontend', '차트·표 조회 화면 (Vue 3 · Nginx)', 'https://lab.ssafy.com/gscode/template-dashboard'),
       ('fullstack', '입력·저장이 있는 업무 앱 (Vue 3 · Spring Boot)', 'https://lab.ssafy.com/gscode/template-fullstack');

INSERT INTO "data_source" ("target", "key", "permission", "display_name", "description")
VALUES ('ATHENA_TABLE', 'sample_mart.sales_daily', '{READ}', '일별 판매 실적 (예시)', '로컬 개발용 예시 데이터 소스'),
       ('SHARED_RDBMS', NULL, '{PRIVATE_APP_TABLE}', '앱 전용 DB (예시)', '플랫폼 PostgreSQL에 앱마다 따로 만드는 DB(확인용 배포는 테스트 DB, 공개 승인 뒤에는 공개 DB, ADR 0035)');
