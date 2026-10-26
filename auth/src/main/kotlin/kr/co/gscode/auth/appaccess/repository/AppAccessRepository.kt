package kr.co.gscode.auth.appaccess.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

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
}
