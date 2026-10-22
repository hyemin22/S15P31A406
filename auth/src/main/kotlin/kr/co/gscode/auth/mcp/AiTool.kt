package kr.co.gscode.auth.mcp

/**
 * AI 코딩 도구 종류입니다(`agent_client_connection.tool`, DB 타입 `ai_tool`).
 * 도구가 동적 등록 때 스스로 적은 이름으로 정하므로 흉내 낼 수 있습니다. 화면 표시와 통계용이고 권한 판단에 쓰지 않습니다.
 */
enum class AiTool {
    CODEX,
    CLAUDE_CODE,
    ETC,
    ;

    companion object {
        fun fromClientName(name: String): AiTool {
            val normalized = name.lowercase()
            return when {
                "claude" in normalized -> CLAUDE_CODE
                "codex" in normalized -> CODEX
                else -> ETC
            }
        }
    }
}
