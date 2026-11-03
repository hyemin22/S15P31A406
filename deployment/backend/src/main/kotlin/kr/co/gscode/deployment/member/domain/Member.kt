package kr.co.gscode.deployment.member.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType

/** 회원입니다. 가입·역할 변경은 인증 서버 작업에서 다루고, 배포 플랫폼은 읽기만 합니다. */
@Entity
@Table(name = "member")
class Member(
    @Id
    @Column(name = "member_id")
    val id: Long,
    @Column(nullable = false)
    val name: String,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val role: MemberRole,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val status: MemberStatus,
    /** 회사 메일 주소입니다. 프로젝트 저장소에 이 주소로 초대합니다(ADR 0018). */
    @Column(nullable = false)
    val email: String = "",
    /** 표시 이름에서 파싱한 부서입니다. 이전 회원은 비어 있을 수 있습니다. 공개 범위의 부서 선택(S15P31A406-418)에 씁니다. */
    @Column(name = "department")
    val department: String? = null,
    /** 표시 이름에서 파싱한 사번입니다. 이전 회원은 비어 있을 수 있습니다. 공개 범위의 사용자 확인(S15P31A406-428)에 씁니다. */
    @Column(name = "employee_no")
    val employeeNo: String? = null,
    /** 폐기되지 않은 프로젝트를 담당할 수 있는 최대 개수입니다. 기본 5개이고 관리자가 운영 관리 화면에서 바꿉니다(USER-06). */
    @Column(name = "project_limit", nullable = false)
    val projectLimit: Int = DEFAULT_PROJECT_LIMIT,
) {
    val isActive: Boolean
        get() = status == MemberStatus.ACTIVE

    companion object {
        /** DB 기본값(`member.project_limit DEFAULT 5`)과 같습니다. */
        const val DEFAULT_PROJECT_LIMIT = 5
    }
}

enum class MemberRole { DEVELOPER, REVIEWER, ADMIN }

enum class MemberStatus { ACTIVE, INACTIVE }
