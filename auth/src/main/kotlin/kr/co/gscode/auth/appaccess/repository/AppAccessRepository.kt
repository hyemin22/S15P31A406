package kr.co.gscode.auth.appaccess.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

/** 앱 주소의 플랫폼 머리말(ADR 0024)에 보여 줄 이름입니다. */
data class AppShellNames(
    val appName: String,
    val memberName: String,
)

data class AppAccess(
    val appId: Long,
    val ownerId: Long,
    val status: String,
    val developmentImage: String?,
    val publicImage: String?,
)

@Repository
class AppAccessRepository(
    private val jdbc: JdbcTemplate,
) {
    fun find(domain: String): AppAccess? =
        jdbc
            .query(
                "SELECT app_id, owner_id, status::text, develop_image_name, deploy_image_name FROM app WHERE domain = ? AND status <> 'DISPOSED'",
                {
                    rs,
                    _,
                    ->
                    AppAccess(
                        rs.getLong("app_id"),
                        rs.getLong("owner_id"),
                        rs.getString("status"),
                        rs.getString("develop_image_name"),
                        rs.getString("deploy_image_name"),
                    )
                },
                domain,
            ).singleOrNull()

    /** 머리말을 열 때(문서 이동마다 한 번)만 읽으므로 앱·회원 캐시 형식에 넣지 않습니다. */
    fun shellNames(
        domain: String,
        memberId: Long,
    ): AppShellNames? =
        jdbc
            .query(
                "SELECT a.name AS app_name, m.name AS member_name FROM app a JOIN member m ON m.member_id = ? " +
                    "WHERE a.domain = ? AND a.status <> 'DISPOSED'",
                { rs, _ -> AppShellNames(rs.getString("app_name"), rs.getString("member_name")) },
                memberId,
                domain,
            ).singleOrNull()
}
