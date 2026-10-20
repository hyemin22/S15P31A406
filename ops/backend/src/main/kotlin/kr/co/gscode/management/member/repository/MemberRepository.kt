package kr.co.gscode.management.member.repository

import kr.co.gscode.management.member.domain.Member
import org.springframework.data.jpa.repository.JpaRepository

interface MemberRepository : JpaRepository<Member, Long>
