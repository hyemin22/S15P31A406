package kr.co.gscode.management.member.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/** 회원입니다. 가입과 역할 변경은 인증 서버가 맡고, 운영 관리는 읽기만 합니다. */
@Entity
@Table(name = "member")
class Member(
    @Column(nullable = false)
    val name: String,
    @Column(name = "sso_subject", nullable = false)
    val ssoSubject: String,
    /** Outlook 알림을 받을 주소입니다. */
    @Column(nullable = false)
    val email: String,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val role: MemberRole = MemberRole.DEVELOPER,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val status: MemberStatus = MemberStatus.ACTIVE,
    @Column(name = "employee_no", length = 50)
    val employeeNo: String? = null,
    @Column(length = 100)
    val department: String? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "member_id")
    var id: Long? = null
        protected set

    /** DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set

    /** DB 기본값과 수정 트리거로 정해집니다. */
    @Generated(event = [EventType.INSERT, EventType.UPDATE])
    @Column(name = "updated_at", insertable = false, updatable = false)
    var updatedAt: OffsetDateTime? = null
        protected set
}

/** 회원 역할입니다. DB 타입 `member_role`과 값이 같아야 합니다. */
enum class MemberRole { DEVELOPER, REVIEWER, ADMIN }

/** 회원 상태입니다. `INACTIVE`는 퇴사자입니다. DB 타입 `member_status`와 값이 같아야 합니다. */
enum class MemberStatus { ACTIVE, INACTIVE }
