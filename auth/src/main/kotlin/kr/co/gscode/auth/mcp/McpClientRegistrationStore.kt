package kr.co.gscode.auth.mcp

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.stereotype.Repository
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant

/** AI 도구가 동적 등록(RFC 7591)으로 받은 등록 정보입니다. 이름은 도구가 스스로 적은 값입니다. */
data class McpClientRegistration(
    val clientId: String,
    val clientName: String,
    val redirectUris: List<String>,
    val issuedAt: Instant,
) {
    val tool: AiTool
        get() = AiTool.fromClientName(clientName)
}

/**
 * 도구 등록을 Redis에 둡니다. DB에는 연결만 두므로 등록은 테이블이 없습니다.
 * 토큰을 발급할 때마다 수명을 늘리고, 그만큼 쓰지 않으면 사라집니다. 사라진 등록의 도구는 다시 등록해 연결합니다.
 */
@Repository
class McpClientRegistrationStore(
    private val redis: StringRedisTemplate,
    private val json: ObjectMapper,
) {
    fun save(
        registration: McpClientRegistration,
        ttl: Duration,
    ) {
        redis.opsForValue().set(McpRedisKeys.client(registration.clientId), json.writeValueAsString(registration), ttl)
    }

    fun find(clientId: String): McpClientRegistration? {
        if (!CLIENT_ID.matches(clientId)) return null
        return redis.opsForValue().get(McpRedisKeys.client(clientId))?.let { json.readValue(it, McpClientRegistration::class.java) }
    }

    fun touch(
        clientId: String,
        ttl: Duration,
    ) {
        redis.expire(McpRedisKeys.client(clientId), ttl)
    }

    private companion object {
        val CLIENT_ID = Regex("mcp-[0-9a-f-]{36}")
    }
}

/** Spring 인가 서버가 쓰는 클라이언트 저장소입니다. 저장한 등록 정보에 [McpClientPolicy]의 고정 설정을 입혀 돌려줍니다. */
class McpRegisteredClientRepository(
    private val store: McpClientRegistrationStore,
    private val policy: McpClientPolicy,
    private val properties: McpOAuthProperties,
) : RegisteredClientRepository {
    override fun save(registeredClient: RegisteredClient) {
        store.save(
            McpClientRegistration(
                clientId = registeredClient.clientId,
                clientName = registeredClient.clientName,
                redirectUris = registeredClient.redirectUris.toList(),
                issuedAt = requireNotNull(registeredClient.clientIdIssuedAt),
            ),
            properties.idleTimeToLive,
        )
    }

    override fun findById(id: String): RegisteredClient? = findByClientId(id)

    override fun findByClientId(clientId: String): RegisteredClient? = store.find(clientId)?.let(policy::registeredClient)
}
