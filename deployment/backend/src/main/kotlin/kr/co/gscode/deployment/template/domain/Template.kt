package kr.co.gscode.deployment.template.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/**
 * 표준 템플릿입니다. 템플릿 목록(TMPL-01)과 프로젝트 등록은 읽기만 하고, 관리자가 운영 관리 「템플릿 관리」(TMPL-04·05, S15P31A406-358)에서
 * 설명·저장소 주소·상태를 고칩니다. 이름은 앱 타입 대응([kr.co.gscode.deployment.project.domain.TemplateAppTypes])의 기준이라 바꾸지 않습니다.
 */
@Entity
@Table(name = "template")
class Template(
    @Id
    @Column(name = "template_id")
    val id: Long,
    @Column(nullable = false)
    val name: String,
    /** 템플릿 저장소 주소입니다. 전체 URL과 `group/project` 경로를 모두 씁니다. TMPL-05로 고치면 `https://{GitLab}/group/project`입니다. */
    @Column(name = "repo_url", nullable = false)
    var repoUrl: String,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var status: TemplateStatus,
    var description: String? = null,
) {
    /** DB 기본값과 수정 트리거로 정해집니다. */
    @Generated(event = [EventType.INSERT, EventType.UPDATE])
    @Column(name = "updated_at", insertable = false, updatable = false)
    var updatedAt: OffsetDateTime? = null

    val isActive: Boolean
        get() = status == TemplateStatus.ACTIVE

    /** 관리자가 고친 값으로 바꿉니다. 값 검증과 마지막 지원 중 템플릿 확인은 호출하는 쪽에서 먼저 합니다. */
    fun update(
        description: String?,
        repoUrl: String,
        status: TemplateStatus,
    ) {
        this.description = description
        this.repoUrl = repoUrl
        this.status = status
    }
}

enum class TemplateStatus { ACTIVE, DEPRECATED }
