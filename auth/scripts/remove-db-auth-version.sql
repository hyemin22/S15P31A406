-- 모든 인증 인스턴스를 Redis epoch 방식으로 전환하고 기존 세션을 재로그인시킨 뒤 수동 적용합니다.
-- 회원 정보와 현재 역할은 유지하며 DB의 인증 버전 컬럼만 제거합니다.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '10s';
ALTER TABLE member DROP COLUMN IF EXISTS auth_version;
COMMIT;
