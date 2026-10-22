package kr.co.gscode.deployment.template.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType

/** 표준 템플릿입니다. 템플릿 관리는 S15P31A406-34에서 다루고, 템플릿 목록(TMPL-01)과 프로젝트 등록은 읽기만 합니다. */
@Entity
@Table(name = "template")
class Template(
    @Id
    @Column(name = "template_id")
    val id: Long,
    @Column(nullable = false)
    val name: String,
    /** 템플릿 저장소 주소입니다. 전체 URL과 `group/project` 경로를 모두 씁니다. */
    @Column(name = "repo_url", nullable = false)
    val repoUrl: String,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val status: TemplateStatus,
    val description: String? = null,
) {
    val isActive: Boolean
        get() = status == TemplateStatus.ACTIVE
}

enum class TemplateStatus { ACTIVE, DEPRECATED }
