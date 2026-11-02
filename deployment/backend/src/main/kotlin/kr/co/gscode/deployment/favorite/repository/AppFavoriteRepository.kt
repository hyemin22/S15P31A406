package kr.co.gscode.deployment.favorite.repository

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.OffsetDateTime

/**
 * 앱 즐겨찾기(`app_favorite`)를 읽고 씁니다. 추가·해제는 행 하나를 넣거나 지우는 멱등 SQL이고,
 * 목록의 조회수는 인증 서버가 기록하는 `app_daily_access`에서 셉니다([FavoriteRow.viewCount]).
 */
@Repository
class AppFavoriteRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /** 이미 즐겨찾기한 앱이면 아무것도 바꾸지 않습니다. 처음 즐겨찾기한 일시를 그대로 둡니다. */
    fun add(
        memberId: Long,
        appId: Long,
    ) {
        jdbc.update(
            "INSERT INTO app_favorite (member_id, app_id) VALUES (:memberId, :appId) ON CONFLICT (member_id, app_id) DO NOTHING",
            mapOf("memberId" to memberId, "appId" to appId),
        )
    }

    fun remove(
        memberId: Long,
        appId: Long,
    ) {
        jdbc.update(
            "DELETE FROM app_favorite WHERE member_id = :memberId AND app_id = :appId",
            mapOf("memberId" to memberId, "appId" to appId),
        )
    }

    /** [appIds] 가운데 [memberId]가 즐겨찾기한 앱 ID입니다. 목록·상세의 `favorite` 값을 한 번에 정합니다. */
    fun findFavoriteAppIds(
        memberId: Long,
        appIds: Collection<Long>,
    ): Set<Long> {
        if (appIds.isEmpty()) return emptySet()
        return jdbc
            .queryForList(
                "SELECT app_id FROM app_favorite WHERE member_id = :memberId AND app_id IN (:appIds)",
                mapOf("memberId" to memberId, "appIds" to appIds),
                Long::class.java,
            ).filterNotNull()
            .toSet()
    }

    /**
     * 운영 중(`OPERATING`)이고 [memberId]가 볼 수 있는(공개 범위 안) 앱의 즐겨찾기를 조회수가 많은 순으로 봅니다. 조회수가 같으면 이름순, 이름도 같으면 앱 ID순입니다.
     * [pattern]은 이름·도메인을 소문자로 바꿔 LIKE로 비교하며, `!`로 `%`·`_`를 이스케이프합니다(PROJ-01과 같음).
     * 조회수는 앱마다 `app_daily_access`의 기본키 앞부분(app_id, env, access_date)으로 셉니다.
     */
    fun findOperating(
        memberId: Long,
        pattern: String,
        limit: Int,
        offset: Long,
    ): List<FavoriteRow> =
        jdbc.query(
            """
            SELECT a.app_id, a.name, a.domain, a.category, f.created_at,
                   (SELECT count(*) FROM app_daily_access d
                     WHERE d.app_id = a.app_id AND d.env = 'PROD'
                       AND d.access_date > $TODAY_KST - $VIEW_COUNT_DAYS) AS view_count
            FROM app_favorite f JOIN app a ON a.app_id = f.app_id
            WHERE f.member_id = :memberId AND a.status = 'OPERATING' AND $SEARCH AND $ALLOWED
            ORDER BY view_count DESC, a.name, a.app_id
            LIMIT :limit OFFSET :offset
            """.trimIndent(),
            mapOf("memberId" to memberId, "pattern" to pattern, "limit" to limit, "offset" to offset),
        ) { rs, _ -> rs.toRow() }

    fun countOperating(
        memberId: Long,
        pattern: String,
    ): Long =
        jdbc.queryForObject(
            """
            SELECT count(*) FROM app_favorite f JOIN app a ON a.app_id = f.app_id
            WHERE f.member_id = :memberId AND a.status = 'OPERATING' AND $SEARCH AND $ALLOWED
            """.trimIndent(),
            mapOf("memberId" to memberId, "pattern" to pattern),
            Long::class.java,
        ) ?: 0

    private fun ResultSet.toRow() =
        FavoriteRow(
            appId = getLong("app_id"),
            name = getString("name"),
            domain = getString("domain"),
            category = getString("category"),
            favoritedAt = getObject("created_at", OffsetDateTime::class.java),
            viewCount = getLong("view_count"),
        )

    companion object {
        /** 조회수를 세는 기간(일). 오늘(KST)을 포함한 최근 30일입니다. */
        const val VIEW_COUNT_DAYS = 30

        /** `app_daily_access.access_date`와 같은 KST 날짜입니다. */
        private const val TODAY_KST = "(CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date"
        private const val SEARCH = "(LOWER(a.name) LIKE :pattern ESCAPE '!' OR a.domain LIKE :pattern ESCAPE '!')"

        /** 공개 범위 밖이 된 앱(S15P31A406-424)은 즐겨찾기를 지우지 않고 숨깁니다. 범위에 다시 들면 보입니다. */
        private const val ALLOWED = "app_access_allowed(a.app_id, :memberId)"
    }
}

/**
 * 즐겨찾기 목록의 한 줄입니다. [viewCount]는 운영(PROD) 환경의 최근 30일(오늘 포함, KST) 일별 접속 행 수로,
 * 같은 사람이 하루에 여러 번 열어도 1입니다(`app_daily_access`는 앱·환경·회원·날짜마다 한 행).
 */
data class FavoriteRow(
    val appId: Long,
    val name: String,
    val domain: String,
    val category: String,
    val favoritedAt: OffsetDateTime,
    val viewCount: Long,
)
