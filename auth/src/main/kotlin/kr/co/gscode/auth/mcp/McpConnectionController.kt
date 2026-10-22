package kr.co.gscode.auth.mcp

import kr.co.gscode.common.auth.PlatformPrincipal
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

/**
 * 배포 포털이 부르는 MCP 연결 API입니다. 포털의 플랫폼 토큰(Bearer)으로만 부르며, MCP 토큰은 대상이 달라 인증 서버가 받지 않습니다.
 * - `GET /api/v1/users/me/ai-connections`: 내 AI 도구 연결 목록(내 설정)
 * - `DELETE /api/v1/users/me/ai-connections/{connectionId}`: 연결 해제
 * - `GET /api/v1/oauth/clients/{clientId}`: 동의 화면에 보일 도구 정보
 */
@RestController
class McpConnectionController(
    private val connections: McpConnectionService,
) {
    @GetMapping("/api/v1/users/me/ai-connections")
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
    ): Map<String, List<McpConnection>> = mapOf("data" to connections.connections(memberId(jwt)))

    @DeleteMapping("/api/v1/users/me/ai-connections/{connectionId}")
    fun disconnect(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable connectionId: String,
    ): ResponseEntity<Any> =
        if (connections.disconnect(memberId(jwt), connectionId)) {
            ResponseEntity.noContent().build()
        } else {
            ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(mapOf("error" to mapOf("code" to "ERR-AUTH-05", "message" to "연결을 찾을 수 없습니다.")))
        }

    @GetMapping("/api/v1/oauth/clients/{clientId}")
    fun client(
        @PathVariable clientId: String,
    ): ResponseEntity<Any> =
        connections.client(clientId)?.let { ResponseEntity.ok(mapOf("data" to it)) }
            ?: ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(mapOf("error" to mapOf("code" to "ERR-AUTH-06", "message" to "등록되지 않은 도구입니다.")))

    private fun memberId(jwt: Jwt): Long = PlatformPrincipal.from(jwt).memberId
}
