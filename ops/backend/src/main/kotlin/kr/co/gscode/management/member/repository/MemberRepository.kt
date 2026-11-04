package kr.co.gscode.management.member.repository

import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface MemberRepository : JpaRepository<Member, Long> {
    /**
     * 이름·사번·부서·이메일에 [pattern]이 들어 있는 회원을 이름순으로 찾습니다(OPS-13). 대소문자를 가리지 않습니다.
     *
     * @param pattern 소문자로 바꾸고 `%`·`_`·`\`를 `\`로 이스케이프한 뒤 앞뒤에 `%`를 붙인 LIKE 패턴
     * @param status 이 상태의 회원만
     * @param pageable 최대 인원
     */
    @Query(
        "SELECT m FROM Member m WHERE m.status = :status " +
            "AND (LOWER(m.name) LIKE :pattern ESCAPE '\\' OR LOWER(m.email) LIKE :pattern ESCAPE '\\' " +
            "OR LOWER(m.employeeNo) LIKE :pattern ESCAPE '\\' OR LOWER(m.department) LIKE :pattern ESCAPE '\\') " +
            "ORDER BY m.name, m.id",
    )
    fun search(
        pattern: String,
        status: MemberStatus,
        pageable: Pageable,
    ): List<Member>

    /** 알림을 받을 관리자 목록처럼, 역할과 상태로 회원을 찾습니다. */
    fun findAllByRoleAndStatus(
        role: MemberRole,
        status: MemberStatus,
    ): List<Member>

    /** 관리자 알림(NOTI-05)의 전체 회원처럼, 상태로만 회원을 찾습니다. */
    fun findAllByStatus(status: MemberStatus): List<Member>

    /** 접속에서 뺄 관리자·승인자처럼, 역할로만 회원을 찾습니다(퇴사자 포함). */
    fun findAllByRoleIn(roles: Collection<MemberRole>): List<Member>
}
