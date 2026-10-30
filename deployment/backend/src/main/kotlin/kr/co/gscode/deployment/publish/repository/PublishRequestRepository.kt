package kr.co.gscode.deployment.publish.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.OffsetDateTime

interface PublishRequestRepository : JpaRepository<PublishRequest, Long> {
    /** 요청 행을 잠가, 여러 승인자가 같은 요청을 동시에 처리해도 판정이 하나만 남게 합니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PublishRequest p WHERE p.id = :id")
    fun findByIdForUpdate(id: Long): PublishRequest?

    /** 요청을 영속성 컨텍스트에 올리지 않고 앱 ID만 읽습니다. 앱 행을 먼저 잠근 뒤 요청을 새로 잠가 읽을 때 씁니다. */
    @Query("SELECT p.app.id FROM PublishRequest p WHERE p.id = :id")
    fun findAppIdById(id: Long): Long?

    fun existsByAppIdAndStatus(
        appId: Long,
        status: PublishRequestStatus,
    ): Boolean

    fun existsByAppIdAndStatusIn(
        appId: Long,
        statuses: Collection<PublishRequestStatus>,
    ): Boolean

    /** 앱 DB 전환 중(PROMOTING)인 요청 ID입니다. 배포 플랫폼이 다시 뜨면 멈춘 전환을 이어 가거나 실패로 끝낼 때 씁니다. */
    @Query("SELECT p.id FROM PublishRequest p WHERE p.status = :status ORDER BY p.id")
    fun findIdsByStatus(status: PublishRequestStatus): List<Long>

    /** 같은 앱에서 [beforeId]보다 먼저 들어와 승인된 요청 중 가장 최근 것입니다. 데이터 소스의 신규 여부를 이 요청과 비교합니다. */
    fun findFirstByAppIdAndStatusAndIdLessThanOrderByIdDesc(
        appId: Long,
        status: PublishRequestStatus,
        beforeId: Long,
    ): PublishRequest?

    /** 앱의 [status]인 요청 하나입니다. 승인 대기 요청은 앱마다 하나뿐이라 프로젝트 상세(PROJ-02)가 심사 중인 요청을 찾을 때 씁니다. */
    fun findFirstByAppIdAndStatus(
        appId: Long,
        status: PublishRequestStatus,
    ): PublishRequest?

    /** 앱의 [statuses]인 요청 중 가장 최근 것입니다. 프로젝트 상세(PROJ-02)가 마지막 심사 결과를 찾을 때 씁니다. */
    fun findFirstByAppIdAndStatusInOrderByIdDesc(
        appId: Long,
        statuses: Collection<PublishRequestStatus>,
    ): PublishRequest?

    /** 앱의 가장 최근 공개 배포 요청입니다. 대시보드(PROJ-08)가 앱의 진행 단계를 정할 때 씁니다. */
    fun findFirstByAppIdOrderByIdDesc(appId: Long): PublishRequest?

    /** [appIds] 가운데 [status]인 요청이 있는 앱 ID입니다. 관리자 전체 앱 목록(PROJ-11)이 승인 대기 앱을 한 번에 찾을 때 씁니다. */
    @Query("SELECT DISTINCT p.app.id FROM PublishRequest p WHERE p.app.id IN :appIds AND p.status = :status")
    fun findAppIdsByStatus(
        appIds: Collection<Long>,
        status: PublishRequestStatus,
    ): List<Long>

    /** [appIds] 앱마다 [status]인 요청의 가장 늦은 심사 결정 일시입니다. 프로젝트 목록(PROJ-01)이 마지막 공개 일시를 한 번에 찾을 때 씁니다. */
    @Query(
        """
        SELECT p.app.id AS appId, MAX(p.closedAt) AS closedAt FROM PublishRequest p
        WHERE p.app.id IN :appIds AND p.status = :status
        GROUP BY p.app.id
        """,
    )
    fun findLatestClosedAtByStatus(
        appIds: Collection<Long>,
        status: PublishRequestStatus,
    ): List<AppClosedAt>

    /** APR-01 승인 목록. 앱·요청자는 주지 않으면 거르지 않습니다. 정렬은 [pageable]로 정합니다. */
    @Query(
        """
        SELECT p FROM PublishRequest p
        WHERE p.status IN :statuses
          AND (:projectId IS NULL OR p.app.id = :projectId)
          AND (:requesterId IS NULL OR p.requester.id = :requesterId)
        """,
    )
    fun search(
        statuses: Collection<PublishRequestStatus>,
        projectId: Long?,
        requesterId: Long?,
        pageable: Pageable,
    ): Page<PublishRequest>
}

/** 앱 ID와 그 앱 요청의 심사 결정 일시입니다. */
interface AppClosedAt {
    val appId: Long
    val closedAt: OffsetDateTime?
}

/** [request] 직전에 승인된 같은 앱의 요청입니다. 처음 공개하는 요청이면 null입니다. */
fun PublishRequestRepository.findPreviousApproval(request: PublishRequest): PublishRequest? =
    findFirstByAppIdAndStatusAndIdLessThanOrderByIdDesc(
        checkNotNull(request.app.id),
        PublishRequestStatus.APPROVED,
        checkNotNull(request.id),
    )
