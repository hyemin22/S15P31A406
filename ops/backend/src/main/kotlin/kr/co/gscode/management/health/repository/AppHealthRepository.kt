package kr.co.gscode.management.health.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.AppHealthId
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock

interface AppHealthRepository : JpaRepository<AppHealth, AppHealthId> {
    /** 헬스 행을 잠그고 읽습니다. 헬스체크와 재시작·복구(기동 중으로 되돌림)가 같은 행을 동시에 바꾸지 않게 합니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockById(id: AppHealthId): AppHealth?

    /** 앱의 모든 환경의 헬스 행을 읽습니다. */
    fun findAllByIdAppId(appId: Long): List<AppHealth>
}
