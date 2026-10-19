package kr.co.gscode.deployment.member.repository

import jakarta.persistence.LockModeType
import kr.co.gscode.deployment.member.domain.Member
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface MemberRepository : JpaRepository<Member, Long> {
    /** 회원 행을 잠가, 같은 회원의 요청을 한 번에 하나씩 처리합니다(예: 1인당 프로젝트 개수 확인). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Member m WHERE m.id = :id")
    fun findByIdForUpdate(id: Long): Member?
}
