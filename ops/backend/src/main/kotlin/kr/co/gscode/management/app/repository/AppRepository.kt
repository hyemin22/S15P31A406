package kr.co.gscode.management.app.repository

import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.OffsetDateTime

interface AppRepository : JpaRepository<App, Long> {
    /**
     * 마지막 접속 시각을 지금 값보다 클 때만 바꿉니다(접속 반영, 기능 명세서 9.2.1). 여러 번 실행해도 결과가 같습니다.
     *
     * @param appId 앱 ID
     * @param accessedAt 새 마지막 접속 시각
     * @param statuses 바꿀 수 있는 저장 상태(가동 중)
     * @return 바뀐 행 수
     */
    @Modifying
    @Query(
        "update App a set a.lastAccessedAt = :accessedAt where a.id = :appId and a.status in :statuses " +
            "and (a.lastAccessedAt is null or a.lastAccessedAt < :accessedAt)",
    )
    fun updateLastAccessedAtIfLater(
        appId: Long,
        accessedAt: OffsetDateTime,
        statuses: Collection<AppStatus>,
    ): Int
}
