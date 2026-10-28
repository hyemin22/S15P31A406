package kr.co.gscode.deployment.template.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.domain.TemplateAppTypes
import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.domain.TemplateStatus
import java.time.OffsetDateTime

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

/** 관리자 템플릿 목록(TMPL-04) 항목이자 수정(TMPL-05) 결과입니다. */
data class AdminTemplateResponse(
    val templateId: Long,
    val name: String,
    val description: String?,
    val repoUrl: String,
    val status: TemplateStatus,
    /** 이 템플릿으로 만드는 앱 타입입니다([TemplateAppTypes]). 대응이 없는 템플릿이면 null이고 새 프로젝트에 쓸 수 없습니다. */
    val appType: AppType?,
    /** 이 템플릿으로 만든 앱 수입니다. 폐기된 앱은 세지 않습니다. */
    val appCount: Long,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun of(
            template: Template,
            appCount: Long,
        ) = AdminTemplateResponse(
            templateId = template.id,
            name = template.name,
            description = template.description,
            repoUrl = template.repoUrl,
            status = template.status,
            appType = TemplateAppTypes.of(template.name),
            appCount = appCount,
            updatedAt = checkNotNull(template.updatedAt),
        )
    }
}

/**
 * 템플릿 수정(TMPL-05)의 본문입니다. 설명·저장소 주소·상태를 모두 다시 보냅니다.
 * 이름은 바꿀 수 없어 받지 않지만, 화면이 목록 항목을 그대로 보낼 수 있도록 [name]은 지금 이름과 같을 때만 받아 줍니다.
 */
data class UpdateTemplateRequest(
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 500, message = "500자 이하로 입력해야 합니다.")
    val repoUrl: String?,
    @field:NotNull(message = REQUIRED)
    val status: TemplateStatus?,
    val name: String? = null,
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}
