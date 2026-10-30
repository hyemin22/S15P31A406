package kr.co.gscode.auth.user.repository

import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.user.dto.CurrentUserResponse
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
class CurrentUserRepository(
    private val jdbc: JdbcTemplate,
    private val oidc: OidcProperties,
) {
    fun findActive(memberId: Long): CurrentUserResponse? =
        jdbc
            .query(
                """SELECT member_id, name, email, employee_no, department, role, sso_subject
                   FROM member WHERE member_id = ? AND status = 'ACTIVE'""",
                { rs, _ ->
                    CurrentUserResponse(
                        rs.getLong("member_id"),
                        rs.getString("name"),
                        rs.getString("email"),
                        rs.getString("employee_no"),
                        rs.getString("department"),
                        PlatformRole.valueOf(rs.getString("role")),
                        oidc.identityProviderOf(rs.getString("sso_subject")),
                    )
                },
                memberId,
            ).singleOrNull()
}
