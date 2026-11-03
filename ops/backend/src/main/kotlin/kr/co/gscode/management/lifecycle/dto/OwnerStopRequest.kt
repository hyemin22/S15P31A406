package kr.co.gscode.management.lifecycle.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size

/** 담당 현업자의 운영 중지(INT-14) 요청입니다. 배포 플랫폼이 담당자인지 확인한 뒤 보냅니다. */
data class OwnerStopRequest(
    /** 중지를 요청한 담당 현업자. 중지 기록의 수행자로 남습니다. */
    @field:NotNull
    val actorId: Long?,
    @field:NotBlank
    @field:Size(max = 500)
    val reason: String?,
)
