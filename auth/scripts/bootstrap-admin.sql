-- 최초 ADMIN 지정용 psql 스크립트. 실제 계정·접속 정보는 기록하지 않습니다.
-- 사용: psql <안전한 접속 설정> -v member_id=<기존 회원 ID> -f bootstrap-admin.sql
-- 운영자가 대상 회원을 확인한 후 수동 실행합니다. 애플리케이션에서 자동 실행하지 않습니다.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '10s';
SELECT pg_advisory_xact_lock(290029);
SELECT set_config('gscode.bootstrap_member_id', :'member_id', true);
DO $$
DECLARE
    target member%ROWTYPE;
BEGIN
    IF EXISTS (SELECT 1 FROM member WHERE role = 'ADMIN' AND status = 'ACTIVE') THEN
        RAISE EXCEPTION '관리자가 이미 존재합니다. 역할 변경 API를 사용하세요.';
    END IF;
    SELECT * INTO target FROM member
        WHERE member_id = current_setting('gscode.bootstrap_member_id')::bigint AND status = 'ACTIVE' FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION '활성 상태의 기존 회원을 지정해야 합니다.';
    END IF;
    UPDATE member SET role = 'ADMIN', auth_version = auth_version + 1 WHERE member_id = target.member_id;
    -- 부트스트랩은 기존 관리자 호출이 없으므로 대상 회원을 actor로 기록합니다.
    INSERT INTO member_role_history(actor_id, member_id, previous_role, new_role)
        VALUES (target.member_id, target.member_id, target.role::text::member_role, 'ADMIN');
END;
$$;
COMMIT;
