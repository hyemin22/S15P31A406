package kr.co.gscode.management.global.response

/** 성공 응답의 공통 형식입니다. 본문을 `data`로 감쌉니다. */
data class ApiResponse<T>(
    val data: T,
)
