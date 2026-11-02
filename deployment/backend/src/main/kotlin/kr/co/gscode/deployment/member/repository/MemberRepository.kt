package kr.co.gscode.deployment.member.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberStatus
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface MemberRepository : JpaRepository<Member, Long> {
    /** 회원 행을 잠가, 같은 회원의 요청을 한 번에 하나씩 처리합니다(예: 1인당 프로젝트 개수 확인). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Member m WHERE m.id = :id")
    fun findByIdForUpdate(id: Long): Member?

    /** [status]인 회원의 부서와 회원 수입니다. 비었거나 공백뿐인 부서는 뺍니다. 공개 범위의 부서 선택 목록(SCOPE-01)입니다. */
    @Query(
        """
        SELECT m.department AS department, COUNT(m) AS memberCount FROM Member m
        WHERE m.status = :status AND m.department IS NOT NULL AND TRIM(m.department) <> ''
        GROUP BY m.department
        ORDER BY m.department
        """,
    )
    fun countByDepartment(status: MemberStatus): List<DepartmentMemberCount>

    /** [departments] 가운데 [status]인 회원이 한 명이라도 있는 부서입니다. 공개 요청(DEP-02)이 고른 부서를 확인할 때 씁니다. */
    @Query("SELECT DISTINCT m.department FROM Member m WHERE m.status = :status AND m.department IN :departments")
    fun findDepartments(
        departments: Collection<String>,
        status: MemberStatus,
    ): List<String>

    /**
     * 이름·부서·이메일에 [pattern]이 든 [status] 회원을 이름순으로 찾습니다(대소문자 무시). [pattern]은 소문자이고 `%`·`_`를 `!`로 이스케이프한
     * LIKE 패턴입니다. 공개 범위의 사용자 검색(SCOPE-02)입니다.
     */
    @Query(
        """
        SELECT m FROM Member m
        WHERE m.status = :status
          AND (LOWER(m.name) LIKE :pattern ESCAPE '!'
               OR LOWER(COALESCE(m.department, '')) LIKE :pattern ESCAPE '!'
               OR LOWER(m.email) LIKE :pattern ESCAPE '!')
        ORDER BY m.name, m.id
        """,
    )
    fun search(
        pattern: String,
        pageable: Pageable,
        status: MemberStatus,
    ): List<Member>
}

/** 부서와 그 부서의 회원 수입니다. */
interface DepartmentMemberCount {
    val department: String
    val memberCount: Long
}
