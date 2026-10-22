package kr.co.gscode.management.lifecycle.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** 수동 중지(OPS-06) 요청입니다. */
data class StopRequest(
    @field:NotBlank
    @field:Size(max = 500)
    val reason: String?,
)
