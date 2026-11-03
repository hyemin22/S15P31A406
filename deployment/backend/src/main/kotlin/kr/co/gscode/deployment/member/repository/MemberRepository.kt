package kr.co.gscode.deployment.member.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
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

    /** [role]이고 [status]인 회원입니다. 공개 요청 · 문의 알림을 받을 관리자를 찾을 때 씁니다(S15P31A406-444, 434). */
    fun findAllByRoleAndStatus(
        role: MemberRole,
        status: MemberStatus,
    ): List<Member>

    /** [status]인 회원의 부서 이름입니다. 비었거나 공백뿐인 부서는 뺍니다. 공개 범위의 부서 선택 목록(SCOPE-01)입니다. */
    @Query(
        """
        SELECT DISTINCT m.department FROM Member m
        WHERE m.status = :status AND m.department IS NOT NULL AND TRIM(m.department) <> ''
        ORDER BY m.department
        """,
    )
    fun findDepartmentNames(status: MemberStatus): List<String>

    /** [departments] 가운데 [status]인 회원이 한 명이라도 있는 부서입니다. 공개 요청(DEP-02)이 고른 부서를 확인할 때 씁니다. */
    @Query("SELECT DISTINCT m.department FROM Member m WHERE m.status = :status AND m.department IN :departments")
    fun findDepartments(
        departments: Collection<String>,
        status: MemberStatus,
    ): List<String>

    /**
     * 이름이 [name]과 같고 사번이 [employeeNo]와 같은(영문 대소문자 무시) [status] 회원입니다. 같은 사람이 회원을 둘 이상 가졌을 때를 위해
     * 최근 회원부터 줍니다. 공개 범위의 사용자 확인(SCOPE-02)입니다. [name]·[employeeNo]는 앞뒤 공백을 지운 값입니다.
     */
    @Query(
        """
        SELECT m FROM Member m
        WHERE m.status = :status AND m.name = :name AND LOWER(m.employeeNo) = LOWER(:employeeNo)
        ORDER BY m.id DESC
        """,
    )
    fun findByNameAndEmployeeNo(
        name: String,
        employeeNo: String,
        pageable: Pageable,
        status: MemberStatus,
    ): List<Member>
}
