package kr.co.gscode.auth.mcp

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** 포털 「AI 도구 연결」에 보일 연결입니다. [expiresAt]까지 쓰지 않으면 정리됩니다. */
data class McpConnection(
    val connectionId: String,
    val tool: AiTool,
    val clientId: String,
    val connectedAt: OffsetDateTime,
    val lastUsedAt: OffsetDateTime,
    val expiresAt: OffsetDateTime,
)

/** 동의 화면에 보일 도구 정보입니다. [clientName]은 도구가 스스로 적은 이름입니다. */
data class McpClientInfo(
    val clientId: String,
    val clientName: String,
    val tool: AiTool,
    val redirectUris: List<String>,
)

/**
 * AI 도구 연결을 조회·해제·정리합니다. 연결 행과 Redis의 토큰 버전을 함께 지워, 끊은 연결의 리프레시 토큰을 바로 쓸 수 없게 합니다.
 * 이미 발급한 액세스 토큰(최대 15분)은 배포 플랫폼이 서명만 확인하므로 만료될 때까지 남습니다.
 */
@Service
@EnableConfigurationProperties(McpOAuthProperties::class)
class McpConnectionService(
    private val connections: AgentClientConnectionRepository,
    private val versions: McpTokenVersions,
    private val registrations: McpClientRegistrationStore,
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) {
    fun connections(memberId: Long): List<McpConnection> =
        connections.findByMember(memberId).map {
            McpConnection(
                connectionId = it.id.toString(),
                tool = it.tool,
                clientId = it.clientId,
                connectedAt = it.createdAt,
                lastUsedAt = it.updatedAt,
                expiresAt = it.updatedAt.plus(properties.idleTimeToLive),
            )
        }

    /** 내 연결 하나를 끊습니다. 없거나 남의 연결이면 false입니다. */
    fun disconnect(
        memberId: Long,
        connectionId: String,
    ): Boolean {
        val id = runCatching { UUID.fromString(connectionId) }.getOrNull() ?: return false
        if (!connections.delete(memberId, id)) return false
        versions.delete(listOf(id))
        return true
    }

    /** 리프레시 토큰을 다시 쓴 것처럼 연결이 의심스러울 때 끊습니다. */
    fun disconnect(connectionId: UUID) {
        connections.delete(connectionId)
        versions.delete(listOf(connectionId))
    }

    /** 회원의 연결을 모두 끊습니다. 역할이 바뀌면 부릅니다. */
    fun disconnectAll(memberId: Long) {
        versions.delete(connections.deleteByMember(memberId))
    }

    fun client(clientId: String): McpClientInfo? =
        registrations.find(clientId)?.let { McpClientInfo(it.clientId, it.clientName, it.tool, it.redirectUris) }

    /** [McpOAuthProperties.idleTimeToLive] 동안 갱신하지 않은 연결을 지우고 지운 수를 돌려줍니다. */
    fun cleanUp(): Int {
        val removed = connections.deleteIdle(clock.instant().minus(properties.idleTimeToLive))
        versions.delete(removed)
        return removed.size
    }
}
