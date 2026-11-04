package kr.co.gscode.management.usage.repository

import kr.co.gscode.management.health.domain.AppEnv
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 접속 기록 테이블(`app_daily_access`, 기능 명세서 9.2.0)을 조회하고 오래된 행을 지웁니다. 기록은 인증 서버가 하고, 운영 관리는 읽기와 삭제만 합니다.
 * 조회하는 접속은 관리자·승인자(`member.role`이 `ADMIN`·`REVIEWER`)를 뺀 회원의 행이고, 환경을 고르지 않으면 DEV·PROD를 합칩니다(9.2.1). 날짜는 KST입니다.
 */
@Repository
class AppDailyAccessRepository(
    private val jdbcClient: JdbcClient,
) {
    fun deleteCollectionSamplesBefore(before: LocalDate): Int =
        jdbcClient
            .sql(
                "DELETE FROM access_collection_sample WHERE checked_at < (:before::date::timestamp AT TIME ZONE 'Asia/Seoul')",
            ).param("before", before)
            .update()

    fun findCollectionGapDates(today: LocalDate): List<LocalDate> =
        jdbcClient
            .sql(
                "SELECT gap_date FROM ops_access_collection_gaps(LEAST(CURRENT_TIMESTAMP, ((:today::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul') - interval '1 microsecond'))",
            ).param("today", today)
            .query { rs, _ -> rs.getObject(1, LocalDate::class.java) }
            .list()

    /**
     * 기간 안의 앱별 마지막 접속 시각을 조회한다.
     *
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @return 앱 ID별 마지막 접속 시각. 접속이 없는 앱은 빠짐
     */
    fun findLastAccessByApp(
        from: LocalDate,
        to: LocalDate,
    ): Map<Long, OffsetDateTime> =
        jdbcClient
            .sql(
                """
                SELECT a.app_id, max(a.last_accessed_at) AS last_accessed_at
                FROM app_daily_access a
                JOIN member m ON m.member_id = a.member_id
                WHERE a.access_date BETWEEN :from AND :to AND m.role NOT IN ('ADMIN', 'REVIEWER')
                GROUP BY a.app_id
                """.trimIndent(),
            ).param("from", from)
            .param("to", to)
            .query { rs, _ -> rs.getLong("app_id") to rs.getObject("last_accessed_at", OffsetDateTime::class.java) }
            .list()
            .toMap()

    /**
     * 기간 안에서 플랫폼 전체에 접속이 하나라도 있는 날을 조회한다. 수집 공백일(9.2.1)을 구할 때 쓴다.
     *
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @return 접속이 있는 날
     */
    fun findAccessDates(
        from: LocalDate,
        to: LocalDate,
    ): Set<LocalDate> =
        jdbcClient
            .sql(
                """
                SELECT DISTINCT a.access_date
                FROM app_daily_access a
                JOIN member m ON m.member_id = a.member_id
                WHERE a.access_date BETWEEN :from AND :to AND m.role NOT IN ('ADMIN', 'REVIEWER')
                """.trimIndent(),
            ).param("from", from)
            .param("to", to)
            .query { rs, _ -> rs.getObject("access_date", LocalDate::class.java) }
            .set()

    /**
     * 앱의 기간 안 날짜별 사용자 수를 조회한다(OPS-05).
     *
     * @param appId 앱 ID
     * @param env 환경. null이면 DEV·PROD를 합치고, 같은 날 두 환경에 접속한 회원은 한 명으로 센다
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @return 날짜별 서로 다른 사용자 수. 접속이 없는 날은 빠짐
     */
    fun findDailyUserCounts(
        appId: Long,
        env: AppEnv?,
        from: LocalDate,
        to: LocalDate,
    ): Map<LocalDate, Long> =
        appAccess(
            "SELECT a.access_date, count(DISTINCT a.member_id) AS user_count ${appAccessFrom(env)} " +
                "AND a.access_date BETWEEN :from AND :to GROUP BY a.access_date",
            appId,
            env,
        ).param("from", from)
            .param("to", to)
            .query { rs, _ -> rs.getObject("access_date", LocalDate::class.java) to rs.getLong("user_count") }
            .list()
            .toMap()

    /**
     * 앱의 기간 안 서로 다른 사용자 수를 조회한다(OPS-05). 날짜별 사용자 수의 합이 아니다.
     *
     * @param appId 앱 ID
     * @param env 환경. null이면 DEV·PROD 합산
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @return 서로 다른 사용자 수
     */
    fun countUsers(
        appId: Long,
        env: AppEnv?,
        from: LocalDate,
        to: LocalDate,
    ): Long =
        appAccess("SELECT count(DISTINCT a.member_id) ${appAccessFrom(env)} AND a.access_date BETWEEN :from AND :to", appId, env)
            .param("from", from)
            .param("to", to)
            .query(Long::class.java)
            .single()

    /**
     * 앱의 마지막 접속 시각을 조회한다(OPS-05). 기간과 상관없이 남아 있는 기록(최대 100일) 전체에서 찾는다.
     *
     * @param appId 앱 ID
     * @param env 환경. null이면 DEV·PROD 합산
     * @return 마지막 접속 시각. 기록이 없으면 null
     */
    fun findLastAccessedAt(
        appId: Long,
        env: AppEnv?,
    ): OffsetDateTime? =
        appAccess("SELECT max(a.last_accessed_at) AS last_accessed_at ${appAccessFrom(env)}", appId, env)
            .query { rs, _ -> rs.getObject("last_accessed_at", OffsetDateTime::class.java) }
            .list()
            .firstOrNull()

    /**
     * 접속 날짜가 [before]보다 이전인 행을 지운다.
     *
     * @param before 이 날짜부터는 남김
     * @return 지운 행 수
     */
    fun deleteBefore(before: LocalDate): Int =
        jdbcClient
            .sql("DELETE FROM app_daily_access WHERE access_date < :before")
            .param("before", before)
            .update()

    /** 앱 하나의 사용자 접속 행을 고르는 `FROM … WHERE`입니다. 관리자·승인자를 빼고, [env]가 있으면 그 환경만 봅니다. */
    private fun appAccessFrom(env: AppEnv?): String =
        "FROM app_daily_access a JOIN member m ON m.member_id = a.member_id " +
            "WHERE a.app_id = :appId AND m.role NOT IN ('ADMIN', 'REVIEWER')" +
            if (env == null) "" else " AND a.env = CAST(:env AS app_env)"

    /** [appAccessFrom]을 쓴 질의에 앱 ID와 환경을 넣습니다. */
    private fun appAccess(
        sql: String,
        appId: Long,
        env: AppEnv?,
    ): JdbcClient.StatementSpec =
        jdbcClient.sql(sql).param("appId", appId).apply {
            if (env != null) param("env", env.name)
        }
}
