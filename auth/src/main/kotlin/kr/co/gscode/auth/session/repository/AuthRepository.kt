package kr.co.gscode.auth.session.repository

import kr.co.gscode.common.auth.PlatformRole
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

/** [department]는 앱 운영 주소의 공개 범위(부서) 판정에 씁니다. 이전 회원은 비어 있을 수 있습니다. */
data class Member(
    val id: Long,
    val role: PlatformRole,
    val active: Boolean,
    val department: String? = null,
    val newlyRegistered: Boolean = false,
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
        val inserted =
            jdbc
                .query(
                    """INSERT INTO member (sso_subject, name, email, employee_no, department, role, status)
                VALUES (?, ?, ?, ?, ?, 'DEVELOPER', 'ACTIVE')
                ON CONFLICT (sso_subject) DO NOTHING
                RETURNING member_id, role, status, department""",
                    { rs, _ -> member(rs).copy(newlyRegistered = true) },
                    subject,
                    name,
                    email,
                    employeeNo,
                    department,
                ).singleOrNull()
        if (inserted != null) return inserted
        // 별도 조회로 신규 여부를 추정하지 않습니다. 고유 제약을 통과한 INSERT 한 건만 신규입니다.
        return jdbc
            .query(
                """UPDATE member SET name = ?, email = ?, employee_no = ?, department = ?
                   WHERE sso_subject = ? RETURNING member_id, role, status, department""",
                { rs, _ -> member(rs) },
                name,
                email,
                employeeNo,
                department,
                subject,
            ).single()
    }

    fun member(id: Long): Member? =
        jdbc
            .query(
                "SELECT member_id, role, status, department FROM member WHERE member_id = ?",
                { rs, _ -> member(rs) },
                id,
            ).singleOrNull()

    private fun member(rs: java.sql.ResultSet) =
        Member(
            rs.getLong("member_id"),
            PlatformRole.valueOf(rs.getString("role")),
            rs.getString("status") == "ACTIVE",
            rs.getString("department"),
        )
}
