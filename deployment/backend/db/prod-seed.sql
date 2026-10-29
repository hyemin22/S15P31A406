-- 운영 초기 데이터. infra/k8s/eks/db-init.sh --seed로 앱 전용 계정(gscode_app)으로 실행합니다.
-- 다시 실행해도 같은 이름의 행을 또 넣지 않습니다. 회원은 SAML 로그인 때 만들어지므로 넣지 않습니다.

-- 표준 템플릿(ADR 0018). 프로젝트를 등록하면 이 저장소를 gscode 그룹에 Fork합니다.
INSERT INTO "template" ("name", "description", "repo_url")
SELECT v.name, v.description, v.repo_url
  FROM (VALUES ('frontend', '차트·표 조회 화면 (Vue 3 · Nginx)', 'https://lab.ssafy.com/gscode/template-dashboard'),
               ('fullstack', '입력·저장이 있는 업무 앱 (Vue 3 · Spring Boot)', 'https://lab.ssafy.com/gscode/template-fullstack'))
       AS v(name, description, repo_url)
 WHERE NOT EXISTS (SELECT 1 FROM "template" t WHERE t."name" = v.name);

-- 앱 전용 DB(ADR 0035). 테이블명(key) 없이 하나만 둡니다. 실제 데이터 소스(Athena 테이블 등)는 운영 관리 화면에서 등록합니다.
INSERT INTO "data_source" ("target", "key", "permission", "display_name", "description")
SELECT 'SHARED_RDBMS', NULL, '{PRIVATE_APP_TABLE}', '앱 전용 DB', '플랫폼 PostgreSQL에 앱마다 따로 만드는 DB(확인용 배포는 테스트 DB, 공개 승인 뒤에는 공개 DB, ADR 0035)'
 WHERE NOT EXISTS (SELECT 1 FROM "data_source" WHERE "target" = 'SHARED_RDBMS' AND "key" IS NULL);
