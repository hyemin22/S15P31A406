package kr.co.gscode.deployment.project.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface AppRepository : JpaRepository<App, Long> {
    /** 지연된 이전 실행 제어 요청이 새 작업에 반영되지 않도록 시작 이벤트를 확인한다. */
    @Query(
        value =
            "SELECT CASE WHEN CAST(:operationId AS bigint) IS NULL THEN ops_app_current_operation(:id) IS NULL " +
                "ELSE EXISTS (SELECT 1 FROM ops_app_running_operation(:id) WHERE lifecycle_event_id = CAST(:operationId AS bigint)) END",
        nativeQuery = true,
    )
    fun matchesLifecycleOperation(
        id: Long,
        operationId: Long?,
    ): Boolean

    /** 상태가 [excluded]가 아닌 앱 행을 잠가 읽습니다. 보통은 [findByIdForUpdate]를 씁니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM App a WHERE a.id = :id AND a.status <> :excluded")
    fun findByIdAndStatusNotForUpdate(
        id: Long,
        excluded: AppStatus,
    ): App?

    /** 상태와 상관없이 앱 행을 잠가 읽습니다. 운영 관리 최종 정리처럼 비활성(`DISPOSED`) 앱도 다뤄야 할 때만 씁니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM App a WHERE a.id = :id")
    fun findAnyStatusByIdForUpdate(id: Long): App?

    fun existsByNameAndStatusNot(
        name: String,
        status: AppStatus,
    ): Boolean

    /** 최근 확인용 배포가 테스트 DB를 쓰는 앱의 ID입니다. 배포 플랫폼이 다시 뜰 때 끝내지 못한 테스트 DB 단계를 정리합니다. */
    @Query("SELECT a.id FROM App a WHERE a.developDeployDbStep IS NOT NULL AND a.status <> :excluded")
    fun findIdsWithDevelopDeployDbStep(excluded: AppStatus): List<Long>

    fun existsByDomainAndStatusNot(
        domain: String,
        status: AppStatus,
    ): Boolean

    /**
     * 이 이름을 쓰는 비활성 앱을 운영 관리에서 백업으로 복구할 수 있는지. 복구하면 앱이 중단 상태로 돌아오므로,
     * 그 기간에는 이름을 다른 앱에 주지 않습니다. 기준은 공유 DB 함수 `ops_app_restorable`입니다(운영 관리와 같은 기준).
     */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM app a WHERE a.name = :name AND ops_app_restorable(a.app_id))", nativeQuery = true)
    fun existsRestorableByName(name: String): Boolean

    /** [existsRestorableByName]과 같은 기준으로 도메인을 봅니다. */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM app a WHERE a.domain = :domain AND ops_app_restorable(a.app_id))", nativeQuery = true)
    fun existsRestorableByDomain(domain: String): Boolean

    fun countByOwnerIdAndStatusNot(
        ownerId: Long,
        status: AppStatus,
    ): Long

    /**
     * PROJ-01 프로젝트 목록. [pattern]은 이름·도메인·설명을 소문자로 바꿔 LIKE로 비교하며, `!`로 `%`·`_`를 이스케이프합니다.
     * 분류·상태는 고를 값을 모두 넘깁니다. 정렬은 [pageable]로 정합니다.
     * [memberId]가 볼 수 없는 앱(공개 범위 밖, S15P31A406-424)은 빼며, 기준은 인증 서버와 같은 공유 DB 함수 `app_access_allowed`입니다.
     */
    @EntityGraph(attributePaths = ["owner"])
    @Query(
        """
        SELECT a FROM App a
        WHERE a.status IN :statuses
          AND a.category IN :categories
          AND (:dataSourceId IS NULL OR EXISTS (SELECT d FROM AppDataSource d WHERE d.app = a AND d.dataSource.id = :dataSourceId))
          AND (LOWER(a.name) LIKE :pattern ESCAPE '!'
               OR a.domain LIKE :pattern ESCAPE '!'
               OR LOWER(COALESCE(a.description, '')) LIKE :pattern ESCAPE '!')
          AND CAST(FUNCTION('app_access_allowed', a.id, :memberId) AS Boolean) = TRUE
        """,
    )
    fun search(
        memberId: Long,
        statuses: Collection<AppStatus>,
        categories: Collection<AppCategory>,
        pattern: String,
        pageable: Pageable,
        dataSourceId: Long? = null,
    ): Page<App>

    /**
     * PROJ-11 관리자 전체 앱 목록. [pattern]은 이름·도메인·담당 현업자 이름을 소문자로 바꿔 LIKE로 비교합니다([search]와 같은 이스케이프).
     * [onlyPending]이면 승인 대기 중인 공개 요청이 있는 앱만, [excludePending]이면 없는 앱만 봅니다. 정렬은 [pageable]로 정합니다.
     */
    @EntityGraph(attributePaths = ["owner"])
    @Query(
        """
        SELECT a FROM App a JOIN a.owner o
        WHERE a.status IN :statuses
          AND a.category IN :categories
          AND (:onlyPending = FALSE OR EXISTS (SELECT p FROM PublishRequest p WHERE p.app = a AND p.status = :pending))
          AND (:excludePending = FALSE OR NOT EXISTS (SELECT p FROM PublishRequest p WHERE p.app = a AND p.status = :pending))
          AND (LOWER(a.name) LIKE :pattern ESCAPE '!'
               OR a.domain LIKE :pattern ESCAPE '!'
               OR LOWER(o.name) LIKE :pattern ESCAPE '!')
        """,
    )
    fun searchForAdmin(
        statuses: Collection<AppStatus>,
        categories: Collection<AppCategory>,
        onlyPending: Boolean,
        excludePending: Boolean,
        pattern: String,
        pageable: Pageable,
        pending: PublishRequestStatus = PublishRequestStatus.PENDING,
    ): Page<App>

    /** PROJ-08 내 대시보드. 최근에 만든 앱부터 보여 줍니다. */
    fun findAllByOwnerIdAndStatusNotOrderByCreatedAtDescIdDesc(
        ownerId: Long,
        status: AppStatus,
    ): List<App>
}

/**
 * 폐기되지 않은 앱 행을 잠가 읽습니다. 같은 앱에 저장소를 두 번 연결하거나, 배포·삭제가 서로 엇갈리지 않게 합니다.
 * 폐기(삭제)된 앱은 null이라, 삭제 뒤에 도착한 웹훅이나 배포 요청이 배포 정의를 다시 만들지 않습니다.
 */
fun AppRepository.findByIdForUpdate(id: Long): App? = findByIdAndStatusNotForUpdate(id, AppStatus.DISPOSED)
