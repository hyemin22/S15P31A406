package kr.co.gscode.management.global.response

/** 페이징 목록 응답의 공통 형식입니다. `page`는 1부터 시작합니다. */
data class PageResponse<T>(
    val data: List<T>,
    val page: Int,
    val totalCount: Long,
)
