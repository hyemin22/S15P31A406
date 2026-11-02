package kr.co.gscode.management.global.response

/** 페이징 목록 응답의 공통 형식입니다. `page`는 1부터 시작합니다. */
data class PageResponse<T>(
    val data: List<T>,
    val page: Int,
    val totalCount: Long,
) {
    companion object {
        /** JPA로 페이징하는 API(NOTI-01·OPS-11)의 `page` 상한. `(page - 1) * size`가 int offset을 넘지 않게 합니다(`size` 최대 100). */
        const val MAX_PAGE = 1_000_000L
    }
}
