package kr.co.gscode.auth.mcp

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 쓰지 않는 MCP 연결을 한 시간마다 정리합니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 * [McpOAuthProperties.idleTimeToLive](기본 7일) 동안 토큰을 갱신하지 않은 `agent_client_connection` 행과 그 토큰 버전을 지웁니다.
 * 도구 등록과 진행 중인 인가 요청은 Redis 수명으로 저절로 사라집니다.
 */
@Component
@ConditionalOnProperty(prefix = "auth.mcp", name = ["enabled"], havingValue = "true")
class McpConnectionCleanup(
    private val connections: McpConnectionService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${auth.mcp.cleanup-interval:PT1H}", initialDelayString = "\${auth.mcp.cleanup-initial-delay:PT5M}")
    fun run() {
        val removed = connections.cleanUp()
        if (removed > 0) log.info("쓰지 않는 MCP 연결 {}개를 정리했습니다.", removed)
    }
}
