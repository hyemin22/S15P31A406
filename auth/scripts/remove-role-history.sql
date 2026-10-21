-- 역할 변경 이력 저장을 제거한 버전으로 전환한 뒤 수동 적용합니다.
-- 기존 이력 데이터와 테이블·인덱스를 삭제하며, 회원 정보와 역할은 유지합니다.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '10s';
DROP TABLE IF EXISTS member_role_history;
COMMIT;
