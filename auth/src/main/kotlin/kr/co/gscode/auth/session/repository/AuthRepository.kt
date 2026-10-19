package kr.co.gscode.auth.session.repository

import kr.co.gscode.auth.token.domain.PlatformRole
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
    fun provision(
        subject: String,
        name: String,
        email: String,
        employeeNo: String,
    ): Member {
        // 외부 IdP의 역할 속성을 신뢰하지 않고 최초 사용자는 현업자로 등록합니다.
        jdbc.update(
            """INSERT INTO member (sso_subject, name, email, employee_no, role, status)
                VALUES (?, ?, ?, ?, 'DEVELOPER', 'ACTIVE') ON CONFLICT (sso_subject) DO NOTHING""",
            subject,
            name,
            email,
            employeeNo,
        )
        return jdbc
            .query(
                "SELECT member_id, role, status FROM member WHERE sso_subject = ?",
                { rs, _ ->
                    Member(rs.getLong("member_id"), PlatformRole.valueOf(rs.getString("role")), rs.getString("status") == "ACTIVE")
                },
                subject,
            ).single()
    }

    fun member(id: Long): Member? =
        jdbc
            .query(
                "SELECT member_id, role, status FROM member WHERE member_id = ?",
                { rs, _ ->
                    Member(rs.getLong("member_id"), PlatformRole.valueOf(rs.getString("role")), rs.getString("status") == "ACTIVE")
                },
                id,
            ).singleOrNull()
}
