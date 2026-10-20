package kr.co.gscode.management.template.repository

import kr.co.gscode.management.template.domain.Template
import org.springframework.data.jpa.repository.JpaRepository

interface TemplateRepository : JpaRepository<Template, Long>
