package kr.co.gscode.management.lifecycle.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * 수동 생명주기 전환(LC-03) 요청입니다. 팀 API 명세의 `action`(STOP·ARCHIVE·DISPOSE) 중 `ARCHIVE`만 받습니다.
 * 중지는 OPS-06을 쓰고 폐기는 수동 API가 없으므로, 그 밖의 값은 400입니다.
 */
data class LifecycleActionRequest(
    @field:NotBlank
    @field:Pattern(regexp = "ARCHIVE", message = "ARCHIVE만 허용합니다")
    val action: String?,
    @field:NotBlank
    @field:Size(max = 500)
    val reason: String?,
)
