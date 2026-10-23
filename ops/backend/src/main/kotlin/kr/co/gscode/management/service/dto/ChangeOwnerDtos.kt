package kr.co.gscode.management.service.dto

import jakarta.validation.constraints.NotNull
import kr.co.gscode.management.lifecycle.dto.OwnerResponse

/** 담당 현업자 변경(OPS-12) 요청입니다. */
data class ChangeOwnerRequest(
    @field:NotNull
    val ownerId: Long?,
)

/** 담당 현업자 변경(OPS-12) 결과입니다. */
data class ChangeOwnerResponse(
    val projectId: Long,
    val owner: OwnerResponse,
)
