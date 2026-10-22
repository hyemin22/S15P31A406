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

/**
 * 프로젝트 이관 요청(PROJ-10)입니다. 저장소만 두고 새 프로젝트를 만들므로 등록과 같은 값을 받습니다. 사용 데이터는 공개 요청마다 고릅니다.
 * 템플릿은 새 프로젝트의 배포 방식(앱 타입)을 정하는 값이며, 저장소 내용은 바꾸지 않습니다.
 */
data class TransferProjectRequest(
    @field:NotBlank(message = "필수 값입니다.")
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val name: String?,
    @field:NotBlank(message = "필수 값입니다.")
    @field:ServiceDomain
    val domain: String?,
    @field:NotNull(message = "필수 값입니다.")
    val type: AppType?,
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
