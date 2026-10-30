package kr.co.gscode.auth.session.repository

import kr.co.gscode.common.auth.PlatformRole
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

data class Member(
    val id: Long,
    val role: PlatformRole,
    val active: Boolean,
)

@Repository
class AuthRepository(
    private val jdbc: JdbcTemplate,
) {
    // 역할 변경의 배타 잠금과 충돌합니다. 트랜잭션이 끝날 때까지 로그인·갱신을 보호합니다.
    fun lockAuthentication() {
        jdbc.execute("SET LOCAL lock_timeout = '5s'")
        jdbc.execute("SET LOCAL statement_timeout = '10s'")
        jdbc.execute("SELECT pg_advisory_xact_lock_shared(290029)")
    }

    fun provision(
        subject: String,
        name: String,
        email: String,
        employeeNo: String?,
        department: String?,
    ): Member {
        // 외부 IdP의 역할 속성을 신뢰하지 않고 최초 사용자는 현업자로 등록합니다.
        // 재로그인은 검증된 프로필만 갱신하고 회원 ID·역할·활성 상태는 유지합니다.
        jdbc.update(
            """INSERT INTO member (sso_subject, name, email, employee_no, department, role, status)
                VALUES (?, ?, ?, ?, ?, 'DEVELOPER', 'ACTIVE')
                ON CONFLICT (sso_subject) DO UPDATE SET
                    name = EXCLUDED.name, email = EXCLUDED.email,
                    employee_no = EXCLUDED.employee_no, department = EXCLUDED.department""",
            subject,
            name,
            email,
            employeeNo,
            department,
        )
        return jdbc
            .query(
                "SELECT member_id, role, status FROM member WHERE sso_subject = ?",
                { rs, _ ->
                    Member(
                        rs.getLong("member_id"),
                        PlatformRole.valueOf(rs.getString("role")),
                        rs.getString("status") == "ACTIVE",
                    )
                },
                subject,
            ).single()
    }

    fun member(id: Long): Member? =
        jdbc
            .query(
                "SELECT member_id, role, status FROM member WHERE member_id = ?",
                { rs, _ ->
                    Member(
                        rs.getLong("member_id"),
                        PlatformRole.valueOf(rs.getString("role")),
                        rs.getString("status") == "ACTIVE",
                    )
                },
                id,
            ).singleOrNull()
}
