package kr.co.gscode.deployment.project.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppType

/**
 * 프로젝트 등록 요청(PROJ-04)입니다. 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 * 앱 타입은 템플릿이 정하므로(`TemplateAppTypes`) `type`은 생략할 수 있고,
 * 보내면 템플릿과 맞는지 서비스에서 확인합니다.
 */
data class CreateProjectRequest(
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val name: String?,
    @field:NotBlank(message = REQUIRED)
    @field:ServiceDomain
    val domain: String?,
    @field:Schema(
        description =
            "생략하면 템플릿이 정합니다(frontend → STATIC_WEBSITE, fullstack → FE_BE). 보내면 이 짝과 같아야 하고, " +
                "FE_ONLY·FE_BE_DB는 새로 만들 수 없습니다.",
    )
    val type: AppType? = null,
    @field:NotNull(message = REQUIRED)
    val category: AppCategory?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
    @field:NotNull(message = REQUIRED)
    val templateId: Long?,
    val dataSourceIds: List<Long> = emptyList(),
    @field:Schema(
        description =
            "기획서 보안 검토(RAG-05)의 reviewId. 거버넌스 RAG가 켜져 있으면 요청자 본인의, FAIL이 아닌, 아직 쓰지 않은 검토여야 합니다. " +
                "검토를 필수로 켠 환경에서는 없으면 거절됩니다(ADR 0044).",
    )
    val planReviewId: Long? = null,
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/**
 * 프로젝트 이관 요청(PROJ-10)입니다. 저장소만 두고 새 프로젝트를 만들므로 등록과 같은 값을 받습니다. 사용 데이터는 공개 요청마다 고릅니다.
 * 템플릿은 새 프로젝트의 배포 방식(앱 타입)을 정하는 값이며, 저장소 내용은 바꾸지 않습니다. `type`은 등록과 같이 생략할 수 있습니다.
 */
data class TransferProjectRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val name: String?,
    @field:NotBlank(message = "필수 값입니다.")
    @field:ServiceDomain
    val domain: String?,
    @field:Schema(
        description =
            "생략하면 템플릿이 정합니다(frontend → STATIC_WEBSITE, fullstack → FE_BE). 보내면 이 짝과 같아야 하고, " +
                "FE_ONLY·FE_BE_DB는 새로 만들 수 없습니다.",
    )
    val type: AppType? = null,
    @field:NotNull(message = "필수 값입니다.")
    val category: AppCategory?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
    @field:NotNull(message = "필수 값입니다.")
    val templateId: Long?,
)

/**
 * 프로젝트 수정 요청(PROJ-05)입니다. 이름과 설명을 함께 보내고, 설명을 비우면 지웁니다.
 * 사용 데이터는 공개 요청(DEP-02)마다 고르므로 여기서 바꾸지 않습니다.
 */
data class UpdateProjectRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val name: String?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
)

/** 담당 현업자의 운영 중지 요청(PROJ-16, S15P31A406-240)입니다. 사유는 중지 기록과 알림에 남습니다. */
data class StopProjectRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 500, message = "500자 이하로 입력해야 합니다.")
    val reason: String?,
)
