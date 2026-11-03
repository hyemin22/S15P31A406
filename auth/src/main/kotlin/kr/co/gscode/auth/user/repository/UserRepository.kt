package kr.co.gscode.auth.user.repository

import kr.co.gscode.auth.oidc.OidcProperties
import kr.co.gscode.auth.user.dto.UserResponse
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.stereotype.Repository
import java.sql.Types
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class UserRepository(
    private val jdbc: JdbcTemplate,
    private val oidc: OidcProperties,
) {
    private val mapper =
        RowMapper { rs, _ ->
            UserResponse(
                rs.getLong("member_id"),
                rs.getString("name"),
                rs.getString("email"),
                rs.getString("employee_no"),
                rs.getString("department"),
                PlatformRole.valueOf(rs.getString("role")),
                rs.getString("status"),
                oidc.identityProviderOf(rs.getString("sso_subject")),
                rs.getInt("project_limit"),
                rs.getObject("created_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.ofHours(9)),
                rs.getObject("updated_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.ofHours(9)),
            )
        }

    fun find(id: Long): UserResponse? = jdbc.query("SELECT * FROM member WHERE member_id = ?", mapper, id).singleOrNull()

    fun search(
        keyword: String,
        role: PlatformRole?,
        page: Int,
        size: Int,
    ): List<UserResponse> =
        jdbc.query(
            """SELECT * FROM member
                WHERE (strpos(lower(name), lower(?)) > 0 OR strpos(lower(email), lower(?)) > 0
                    OR strpos(lower(employee_no), lower(?)) > 0 OR strpos(lower(department), lower(?)) > 0)
                AND (? = '' OR role::text = ?) ORDER BY member_id LIMIT ? OFFSET ?""",
            mapper,
            keyword,
            keyword,
            keyword,
            keyword,
            role?.name.orEmpty(),
            role?.name.orEmpty(),
            size,
            (page.toLong() - 1) * size,
        )

    fun count(
        keyword: String,
        role: PlatformRole?,
    ): Long =
        requireNotNull(
            jdbc.queryForObject(
                """SELECT count(*) FROM member
                WHERE (strpos(lower(name), lower(?)) > 0 OR strpos(lower(email), lower(?)) > 0
                    OR strpos(lower(employee_no), lower(?)) > 0 OR strpos(lower(department), lower(?)) > 0)
                AND (? = '' OR role::text = ?)""",
                Long::class.java,
                keyword,
                keyword,
                keyword,
                keyword,
                role?.name.orEmpty(),
                role?.name.orEmpty(),
            ),
        )

    // 모든 역할 변경과 최초 관리자 설정에서 같은 잠금을 사용합니다. 대기 후 현재 권한을 재검사합니다.
    fun lockRoleChanges() {
        // 트랜잭션 종료 시 원복되므로 커넥션 풀의 다음 요청에는 영향을 주지 않습니다.
        jdbc.execute("SET LOCAL lock_timeout = '5s'")
        jdbc.execute("SET LOCAL statement_timeout = '10s'")
        jdbc.execute("SELECT pg_advisory_xact_lock(290029)")
    }

    fun activeAdminCount(): Long =
        requireNotNull(
            jdbc.queryForObject("SELECT count(*) FROM member WHERE role = 'ADMIN' AND status = 'ACTIVE'", Long::class.java),
        )

    fun changeRole(
        userId: Long,
        role: PlatformRole,
    ) {
        check(
            jdbc.update(
                "UPDATE member SET role = ? WHERE member_id = ?",
                SqlParameterValue(Types.OTHER, role.name),
                userId,
            ) ==
                1,
        )
    }

    fun changeProjectLimit(
        userId: Long,
        projectLimit: Int,
    ): Boolean = jdbc.update("UPDATE member SET project_limit = ? WHERE member_id = ?", projectLimit, userId) == 1
}
