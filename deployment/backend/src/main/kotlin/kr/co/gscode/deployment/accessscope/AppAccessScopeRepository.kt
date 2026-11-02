package kr.co.gscode.deployment.accessscope

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository

/**
 * 앱의 유효 공개 범위를 읽습니다(S15P31A406-424). 범위를 고르는 규칙은 인증 서버의 운영 주소 판정과 같은 공유 DB 함수
 * `app_access_publish_request`(가장 최근에 승인된 공개 요청, 없으면 사내 전체)와 `app_access_allowed`(담당 현업자·승인자·관리자,
 * 사내 전체, 부서·회원 범위)에만 둡니다(`common/db/schema.sql`).
 */
@Repository
class AppAccessScopeRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /** [memberId]가 앱을 볼 수 있는지입니다. 앱 스토어 목록·검색·상세·즐겨찾기·썸네일이 이 값으로 공개 범위 밖 사용자에게 앱을 숨깁니다. */
    fun allowed(
        appId: Long,
        memberId: Long,
    ): Boolean =
        jdbc.queryForObject(
            "SELECT app_access_allowed(:appId, :memberId)",
            mapOf("appId" to appId, "memberId" to memberId),
            Boolean::class.java,
        ) == true

    /** 앱마다 유효 공개 범위가 사내 전체(공개)인지 일부 공개인지입니다. 카드·상세의 공개 범위 배지가 씁니다. */
    fun types(appIds: Collection<Long>): Map<Long, AccessScopeType> {
        if (appIds.isEmpty()) return emptyMap()
        return jdbc
            .query(
                """
                SELECT a.app_id, COALESCE(r.access_company_wide, true) AS company_wide
                FROM app a
                LEFT JOIN publish_request r ON r.publish_request_id = app_access_publish_request(a.app_id)
                WHERE a.app_id IN (:appIds)
                """.trimIndent(),
                mapOf("appIds" to appIds),
            ) { rs, _ ->
                rs.getLong("app_id") to if (rs.getBoolean("company_wide")) AccessScopeType.COMPANY_WIDE else AccessScopeType.LIMITED
            }.toMap()
    }

    fun type(appId: Long): AccessScopeType = types(listOf(appId))[appId] ?: AccessScopeType.COMPANY_WIDE

    /** 일부 공개인 앱이 고른 부서(이름순)와 사용자 수입니다. 사내 전체면 null입니다. */
    fun targets(appId: Long): AccessScopeTargets? =
        jdbc
            .query(
                """
                SELECT ARRAY(SELECT d.department FROM publish_request_access_department d
                             WHERE d.publish_request_id = r.publish_request_id ORDER BY d.department) AS departments,
                       (SELECT count(*) FROM publish_request_access_member m WHERE m.publish_request_id = r.publish_request_id) AS member_count
                FROM publish_request r
                WHERE r.publish_request_id = app_access_publish_request(:appId) AND NOT r.access_company_wide
                """.trimIndent(),
                mapOf("appId" to appId),
            ) { rs, _ ->
                AccessScopeTargets(
                    (rs.getArray("departments").array as Array<*>).map { it as String },
                    rs.getInt("member_count"),
                )
            }.singleOrNull()
}
