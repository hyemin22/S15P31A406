package kr.co.gscode.app.clienterror.dto

// 프론트엔드 src/lib/clientErrors.ts가 보내는 본문입니다. 빠진 값이 있어도 받을 수 있게 모두 비워 둘 수 있습니다.
data class ClientErrorRequest(
    val message: String? = null,
    val stack: String? = null,
    val page: String? = null,
)
