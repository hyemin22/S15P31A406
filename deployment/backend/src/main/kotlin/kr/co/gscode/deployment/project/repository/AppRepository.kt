package kr.co.gscode.deployment.project.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface AppRepository : JpaRepository<App, Long> {
    /** 앱 행을 잠가, 같은 앱에 저장소를 두 번 연결하지 않게 합니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM App a WHERE a.id = :id")
    fun findByIdForUpdate(id: Long): App?

    fun existsByNameAndStatusNot(
        name: String,
        status: AppStatus,
    ): Boolean

    fun existsByDomainAndStatusNot(
        domain: String,
        status: AppStatus,
    ): Boolean

    fun countByOwnerIdAndStatusNot(
        ownerId: Long,
        status: AppStatus,
    ): Long
}
