package kr.co.gscode.management.service.repository

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthState
import kr.co.gscode.management.service.domain.HealthCounts
import kr.co.gscode.management.service.domain.ServiceFilter
import kr.co.gscode.management.service.domain.ServiceRow
import kr.co.gscode.management.service.domain.ServiceSort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 운영 현황 요약(OPS-09)과 앱 목록(OPS-01)의 조회입니다(기능 명세서 9.1.1·9.1.2).
 * 비활성·심사 중은 정리(B)의 DB 함수 `ops_app_lifecycle`로, 앱 단위 헬스는 `ops_app_health`로 SQL에서 거르고 셉니다.
 * 그래서 카드 숫자와 같은 조건의 목록 건수가 일치합니다.
 */
@Repository
class ServiceQueryRepository(
    private val jdbcClient: JdbcClient,
) {
    /**
     * 가동·비활성 앱 중 앱 단위 헬스가 장애·확인 불가인 앱 수를 센다(장애 카드).
     *
     * @return 장애·확인 불가 앱 수
     */
    fun countHealth(): HealthCounts =
        jdbcClient
            .sql(
                """
                SELECT count(*) FILTER (WHERE h.app_health = 'UNHEALTHY') AS unhealthy,
                       count(*) FILTER (WHERE h.app_health = 'UNKNOWN') AS unknown
                FROM (SELECT ops_app_health(app_id) AS app_health FROM app WHERE status IN ('DEVELOPING', 'OPERATING')) h
                """.trimIndent(),
            ).query { rs, _ -> HealthCounts(rs.getInt("unhealthy"), rs.getInt("unknown")) }
            .single()

    /**
     * 필터에 맞는 앱을 한 페이지 조회한다.
     *
     * @param today KST 기준 오늘(비활성 판정)
     * @param offset 건너뛸 행 수
     * @param limit 가져올 행 수
     * @return 정렬한 앱 행
     */
    fun findPage(
        filter: ServiceFilter,
        today: LocalDate,
        offset: Long,
        limit: Int,
        department: String? = null,
    ): List<ServiceRow> {
        val (where, params) = whereOf(filter, department)
        return jdbcClient
            .sql(
                """
                $BASE
                SELECT b.*, m.member_id, m.name AS owner_name, m.employee_no, m.department, m.status::text AS owner_status
                FROM base b
                JOIN member m ON m.member_id = b.owner_id
                WHERE $where
                ORDER BY ${orderOf(filter.sort)}
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            ).params(params + mapOf("today" to today, "limit" to limit, "offset" to offset))
            .query { rs, _ -> rs.toRow() }
            .list()
    }

    /**
     * 필터에 맞는 앱 수를 센다.
     *
     * @param today KST 기준 오늘(비활성 판정)
     * @return 앱 수
     */
    fun count(
        filter: ServiceFilter,
        today: LocalDate,
        department: String? = null,
    ): Long {
        val (where, params) = whereOf(filter, department)
        return jdbcClient
            .sql("$BASE SELECT count(*) FROM base b WHERE $where")
            .params(params + mapOf("today" to today))
            .query(Long::class.java)
            .single()
    }

    private fun whereOf(
        filter: ServiceFilter,
        department: String?,
    ): Pair<String, Map<String, Any>> {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()
        department?.let {
            conditions += "EXISTS (SELECT 1 FROM member owner WHERE owner.member_id = b.owner_id AND owner.department = :department)"
            params["department"] = it
        }
        if (filter.statuses == null) {
            conditions += "b.status <> 'DISPOSED'"
        } else {
            conditions += "b.status IN (:statuses)"
            // 이전 보관(ARCHIVED) 앱은 중단과 같이 다루므로 중단을 고르면 함께 준다.
            params["statuses"] =
                filter.statuses
                    .flatMap { if (it == AppStatus.STOPPED) listOf(it, AppStatus.ARCHIVED) else listOf(it) }
                    .distinct()
                    .map { it.name }
        }
        // 앱 DB를 쓰는 FE_BE 앱은 「프론트엔드 + 백엔드 + DB」(FE_BE_DB)로 거릅니다(S15P31A406-476).
        filter.types?.let { types ->
            conditions +=
                types.joinToString(" OR ", "(", ")") {
                    when (it) {
                        AppType.FE_BE -> "(b.type = 'FE_BE' AND NOT b.uses_app_database)"
                        AppType.FE_BE_DB -> "b.uses_app_database"
                        else -> "b.type = '${it.name}'"
                    }
                }
        }
        filter.reviewing?.let { conditions += if (it) "b.reviewing" else "NOT b.reviewing" }
        filter.inactive?.let { conditions += if (it) "b.inactive" else "NOT b.inactive" }
        filter.health?.let {
            conditions += "b.app_health = :health"
            params["health"] = it.name
        }
        filter.ownerId?.let {
            conditions += "b.owner_id = :ownerId"
            params["ownerId"] = it
        }
        // 키워드는 앱 이름이나 담당자 이름·사번 일부로 찾습니다.
        filter.keyword?.takeIf { it.isNotBlank() }?.let {
            conditions += "(strpos(lower(b.name), lower(:keyword)) > 0 OR EXISTS (SELECT 1 FROM member kw " +
                "WHERE kw.member_id = b.owner_id AND (strpos(lower(kw.name), lower(:keyword)) > 0 " +
                "OR strpos(lower(kw.employee_no), lower(:keyword)) > 0)))"
            params["keyword"] = it.trim()
        }
        return conditions.joinToString(" AND ") to params
    }

    private fun orderOf(sort: ServiceSort): String =
        when (sort) {
            ServiceSort.LAST_ACCESSED_AT -> "b.last_accessed_at ASC NULLS FIRST, b.app_id"
            ServiceSort.NAME -> "b.name, b.app_id"
        }

    private fun ResultSet.toRow(): ServiceRow =
        ServiceRow(
            appId = getLong("app_id"),
            name = getString("name"),
            type = AppType.valueOf(getString("type")),
            status = AppStatus.valueOf(getString("status")),
            environments =
                listOfNotNull(
                    AppEnv.PROD.takeIf { getString("deploy_image_name") != null },
                    AppEnv.DEV.takeIf {
                        getString("develop_image_name") !=
                            null
                    },
                ),
            lastAccessedAt = getObject("last_accessed_at", OffsetDateTime::class.java),
            owner =
                ServiceRow.Owner(
                    memberId = getLong("member_id"),
                    name = getString("owner_name"),
                    retired = getString("owner_status") == "INACTIVE",
                    employeeNo = getString("employee_no"),
                    department = getString("department"),
                ),
            appHealth = HealthState.valueOf(getString("app_health")),
            healthChecked = getBoolean("health_checked"),
            usesAppDatabase = getBoolean("uses_app_database"),
        )

    private companion object {
        /**
         * 앱마다 파생 상태와 앱 단위 헬스를 붙인 기본 행. 필터는 이 행 위에서 겁니다.
         * `uses_app_database`는 앱 데이터를 저장하는 앱인지입니다. 지난 `FE_BE_DB`이거나, 앱 전용 DB·테이블 데이터 소스
         * (공용 RDBMS의 `PRIVATE_APP_TABLE` 권한)가 있는 `FE_BE`입니다(S15P31A406-476).
         */
        val BASE =
            """
            WITH base AS (
              SELECT a.app_id, a.name, a.type::text AS type, a.status::text AS status, a.develop_image_name, a.deploy_image_name,
                     a.last_accessed_at, a.owner_id, l.reviewing, l.inactive,
                     ops_app_health(a.app_id) AS app_health, ops_app_health_checked(a.app_id) AS health_checked,
                     a.type = 'FE_BE_DB' OR (a.type = 'FE_BE' AND EXISTS (
                       SELECT 1 FROM app_data_source ads JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                       WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
                     )) AS uses_app_database
              FROM ops_app_lifecycle(:today) l
              JOIN app a ON a.app_id = l.app_id
            )
            """.trimIndent()
    }
}
