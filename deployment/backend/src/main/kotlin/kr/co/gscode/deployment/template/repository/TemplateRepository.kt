package kr.co.gscode.deployment.template.repository

import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.domain.TemplateStatus
import org.springframework.data.jpa.repository.JpaRepository

interface TemplateRepository : JpaRepository<Template, Long> {
    fun findAllByStatusOrderByIdAsc(status: TemplateStatus): List<Template>
}
