package kr.co.gscode.management.usage.client

import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 접속 이벤트(ClickHouse, 기능 명세서 9.2.0)를 조회합니다. 접속은 `kind = page`이고 `userId`가 있는 이벤트이며, DEV·PROD를 합칩니다.
 * 헬스체크 요청은 `userId`가 없어 빠집니다. 날짜는 KST이고, 조회에 실패하면 예외를 던집니다.
 */
interface AccessEventClient {
    /**
     * 기간 안의 앱별 마지막 접속 시각을 조회한다.
     *
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @param excludedMemberIds 접속으로 보지 않을 회원(관리자·승인자)
     * @return 앱 ID별 마지막 접속 시각. 접속이 없는 앱은 빠짐
     */
    fun lastAccessByApp(
        from: LocalDate,
        to: LocalDate,
        excludedMemberIds: Set<Long>,
    ): Map<Long, OffsetDateTime>

    /**
     * 기간 안의 날짜별 플랫폼 전체 접속 수를 조회한다.
     *
     * @param from 첫날(포함)
     * @param to 마지막 날(포함)
     * @param excludedMemberIds 접속으로 보지 않을 회원(관리자·승인자)
     * @return 날짜별 접속 수. 접속이 없는 날은 빠질 수 있음
     */
    fun dailyVisitCounts(
        from: LocalDate,
        to: LocalDate,
        excludedMemberIds: Set<Long>,
    ): Map<LocalDate, Long>
}
