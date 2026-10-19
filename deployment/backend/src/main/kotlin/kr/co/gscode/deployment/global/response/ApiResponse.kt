package kr.co.gscode.deployment.global.response

/** 성공 응답의 공통 형식입니다. 본문을 `data`로 감쌉니다. */
data class ApiResponse<T>(
    val data: T,
)

/** 페이징 목록 응답입니다. `page`는 1부터 시작합니다. */
data class PageResponse<T>(
    val data: List<T>,
    val page: Int,
    val totalCount: Long,
)
