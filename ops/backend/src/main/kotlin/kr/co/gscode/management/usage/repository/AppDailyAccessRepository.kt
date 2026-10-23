package kr.co.gscode.management.usage.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 접속 기록 테이블(`app_daily_access`, 기능 명세서 9.2.0)을 조회하고 오래된 행을 지웁니다. 기록은 인증 서버가 하고, 운영 관리는 읽기와 삭제만 합니다.
 * 조회하는 접속은 관리자·승인자(`member.role`이 `ADMIN`·`REVIEWER`)를 뺀 회원의 행이고, DEV·PROD를 합칩니다(9.2.1). 날짜는 KST입니다.
 */
@Repository
class AppDailyAccessRepository(
    private val jdbcClient: JdbcClient,
) {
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
}
