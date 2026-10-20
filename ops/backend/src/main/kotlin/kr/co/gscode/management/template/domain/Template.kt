package kr.co.gscode.management.template.domain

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

/** 표준 템플릿입니다. 템플릿 관리는 배포 플랫폼이 맡고, 운영 관리는 읽기만 합니다. */
@Entity
@Table(name = "template")
class Template(
    @Column(nullable = false)
    val name: String,
    /** 템플릿 저장소 주소입니다. */
    @Column(name = "repo_url", nullable = false)
    val repoUrl: String,
    val description: String? = null,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val status: TemplateStatus = TemplateStatus.ACTIVE,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "template_id")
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

/** 템플릿 상태입니다. DB 타입 `template_status`와 값이 같아야 합니다. */
enum class TemplateStatus { ACTIVE, DEPRECATED }
