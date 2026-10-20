package kr.co.gscode.deployment.publish.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface PublishRequestRepository : JpaRepository<PublishRequest, Long> {
    /** 요청 행을 잠가, 여러 승인자가 같은 요청을 동시에 처리해도 판정이 하나만 남게 합니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PublishRequest p WHERE p.id = :id")
    fun findByIdForUpdate(id: Long): PublishRequest?

    fun existsByAppIdAndStatus(
        appId: Long,
        status: PublishRequestStatus,
    ): Boolean
}
