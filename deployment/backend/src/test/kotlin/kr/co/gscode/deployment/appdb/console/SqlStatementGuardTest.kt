package kr.co.gscode.deployment.appdb.console

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqlStatementGuardTest {
    @Test
    fun `한 문장은 통과하고 맨 끝 세미콜론은 뗀다`() {
        assertEquals("SELECT 1", SqlStatementGuard.check("SELECT 1").statement)
        assertEquals("SELECT 1", SqlStatementGuard.check("  SELECT 1 ;  -- 끝\n").statement)
        assertEquals("SELECT 1", SqlStatementGuard.check("SELECT 1;;").statement)
        assertEquals("WITH", SqlStatementGuard.check("/* 설명 */ with x AS (SELECT 1) SELECT * FROM x").keyword)
    }

    @Test
    fun `문자열·식별자·달러 인용·주석 안의 세미콜론은 문장 경계가 아니다`() {
        listOf(
            "SELECT 'a;b'",
            "SELECT 'it''s; fine'",
            "SELECT E'a\\';b'",
            "SELECT \"col;name\" FROM t",
            "SELECT \$\$a;b\$\$",
            "SELECT \$fn\$ ; \$fn\$",
            "SELECT 1 -- ; DROP TABLE t\n",
            "SELECT 1 /* ; /* 중첩 ; */ ; */",
            "SELECT a\$1 FROM t",
        ).forEach { assertTrue(SqlStatementGuard.check(it).allowed, it) }
    }

    @Test
    fun `여러 문장은 거절한다`() {
        listOf(
            "SELECT 1; SELECT 2",
            "SELECT 'a;b'; DELETE FROM t",
            "SELECT 1; /* 주석 */ RESET ROLE",
        ).forEach {
            val result = SqlStatementGuard.check(it)
            assertFalse(result.allowed, it)
            assertEquals("한 번에 한 문장만 실행할 수 있습니다.", result.reason)
        }
    }

    @Test
    fun `트랜잭션 제어·세션 설정·COPY·DO는 첫 낱말로 거절한다`() {
        listOf(
            "BEGIN",
            "commit",
            "Rollback",
            "SAVEPOINT a",
            "SET ROLE \"app-1.prod-admin\"",
            "SET SESSION AUTHORIZATION postgres",
            "RESET ROLE",
            "  -- 주석 뒤에도\nset statement_timeout = 0",
            "/* 주석 */ COPY t FROM '/etc/passwd'",
            "LISTEN x",
            "NOTIFY x",
            "DO \$\$ BEGIN END \$\$",
            "START TRANSACTION",
            "END",
            "DISCARD ALL",
        ).forEach { assertFalse(SqlStatementGuard.check(it).allowed, it) }
        // 같은 낱말이 문장 안에 있는 것은 괜찮습니다.
        assertTrue(SqlStatementGuard.check("UPDATE t SET name = 'begin'").allowed)
        assertTrue(SqlStatementGuard.check("SELECT set_name FROM t").allowed)
    }

    @Test
    fun `빈 문장과 닫히지 않은 따옴표는 거절한다`() {
        assertEquals("실행할 문장이 없습니다.", SqlStatementGuard.check(" -- 주석만\n /* */ ;").reason)
        assertEquals("닫히지 않은 따옴표나 주석이 있습니다.", SqlStatementGuard.check("SELECT 'a").reason)
        assertEquals("닫히지 않은 따옴표나 주석이 있습니다.", SqlStatementGuard.check("SELECT 1 /* a").reason)
        assertEquals("닫히지 않은 따옴표나 주석이 있습니다.", SqlStatementGuard.check("SELECT \$x\$ a").reason)
    }
}
