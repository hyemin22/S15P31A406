package kr.co.gscode.deployment.template.dto

import kr.co.gscode.deployment.template.domain.Template

/** 템플릿 목록(TMPL-01)의 항목입니다. 저장소 주소는 템플릿 상세(TMPL-02)에서 보여 줍니다. */
data class TemplateResponse(
    val templateId: Long,
    val name: String,
    val description: String?,
) {
    companion object {
        fun of(template: Template) = TemplateResponse(template.id, template.name, template.description)
    }
}
