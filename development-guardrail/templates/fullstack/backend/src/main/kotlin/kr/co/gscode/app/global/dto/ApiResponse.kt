package kr.co.gscode.app.global.dto

// 성공 응답은 data로 감쌉니다. 프론트엔드의 src/lib/api.ts가 이 형식을 읽습니다.
data class ApiResponse<T>(
    val data: T,
)
