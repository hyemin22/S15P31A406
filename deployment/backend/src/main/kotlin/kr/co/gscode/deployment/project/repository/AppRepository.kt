package kr.co.gscode.deployment.project.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface AppRepository : JpaRepository<App, Long> {
    /** 상태가 [excluded]가 아닌 앱 행을 잠가 읽습니다. 보통은 [findByIdForUpdate]를 씁니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM App a WHERE a.id = :id AND a.status <> :excluded")
    fun findByIdAndStatusNotForUpdate(
        id: Long,
        excluded: AppStatus,
    ): App?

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

    /**
     * PROJ-01 프로젝트 목록. [pattern]은 이름·도메인·설명을 소문자로 바꿔 LIKE로 비교하며, `!`로 `%`·`_`를 이스케이프합니다.
     * 분류·상태는 고를 값을 모두 넘깁니다. 정렬은 [pageable]로 정합니다.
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
        """,
    )
    fun search(
        statuses: Collection<AppStatus>,
        categories: Collection<AppCategory>,
        pattern: String,
        pageable: Pageable,
        dataSourceId: Long? = null,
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
