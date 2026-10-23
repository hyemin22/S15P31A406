package kr.co.gscode.management.usage.client

import kr.co.gscode.management.global.fake.FakeImplementation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 접속 이벤트 수집 경로(기능 명세서 미결 3)와 ClickHouse 연동이 생기기 전까지 쓰는 가짜 클라이언트. 접속 데이터가 없다고 답합니다.
 * 그래서 최근 30일이 모두 수집 공백일이 되어 현업자 알림·자동 중지를 건너뜁니다(9.2.1). 가짜 데이터로 앱이 자동 중지되지 않게 하려는 것입니다.
 * 실제 클라이언트를 만들면 지웁니다.
 */
@Component
@FakeImplementation("S15P31A406-190 접속 기록 테이블")
class FakeAccessEventClient : AccessEventClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun lastAccessByApp(
        from: LocalDate,
        to: LocalDate,
        excludedMemberIds: Set<Long>,
    ): Map<Long, OffsetDateTime> {
        log.warn("[가짜 접속 이벤트] 수집 경로가 없어 접속 데이터가 없습니다. from={}, to={}", from, to)
        return emptyMap()
    }

    override fun dailyVisitCounts(
        from: LocalDate,
        to: LocalDate,
        excludedMemberIds: Set<Long>,
    ): Map<LocalDate, Long> = emptyMap()
}
