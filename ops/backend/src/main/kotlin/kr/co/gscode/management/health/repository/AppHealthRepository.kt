package kr.co.gscode.management.health.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.AppHealthId
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface AppHealthRepository : JpaRepository<AppHealth, AppHealthId> {
    /** 헬스 행을 잠그고 읽습니다. 헬스체크와 재시작(기동 중으로 되돌림)이 같은 행을 동시에 바꾸지 않게 합니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockById(id: AppHealthId): AppHealth?

    /** 앱의 모든 환경의 헬스 행을 읽습니다. */
    fun findAllByIdAppId(appId: Long): List<AppHealth>

    /** 앱의 모든 환경의 헬스 행을 지웁니다. 중단을 마칠 때 부릅니다. */
    @Modifying
    @Query("DELETE FROM AppHealth h WHERE h.id.appId = :appId")
    fun deleteAllByAppId(appId: Long): Int

    /** 여러 앱의 헬스 행을 한 번에 읽습니다(목록의 환경별 헬스). */
    fun findAllByIdAppIdIn(appIds: Collection<Long>): List<AppHealth>

    /**
     * 앱이 지금 헬스체크 대상인지 DB 함수 `ops_app_health_checked`로 판단합니다(기능 명세서 9.1.4).
     *
     * @return 대상이면 true. 앱이 없으면 null
     */
    @Query(value = "SELECT ops_app_health_checked(:appId)", nativeQuery = true)
    fun isHealthChecked(appId: Long): Boolean?
}
