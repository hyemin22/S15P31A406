package kr.co.gscode.deployment.project.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppType

/** 프로젝트 등록 요청(PROJ-04)입니다. 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다. */
data class CreateProjectRequest(
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val name: String?,
    @field:NotBlank(message = REQUIRED)
    @field:ServiceDomain
    val domain: String?,
    @field:NotNull(message = REQUIRED)
    val type: AppType?,
    @field:NotNull(message = REQUIRED)
    val category: AppCategory?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
    @field:NotNull(message = REQUIRED)
    val templateId: Long?,
    val dataSourceIds: List<Long> = emptyList(),
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}
