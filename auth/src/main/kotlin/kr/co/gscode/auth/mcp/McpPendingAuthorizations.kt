package kr.co.gscode.auth.mcp

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.stereotype.Repository
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** 도구가 보낸 인가 요청입니다. 코드를 토큰으로 바꿀 때 리디렉션 주소와 PKCE(`code_challenge`)를 다시 확인하려고 둡니다. */
data class McpAuthorizationRequest(
    val authorizationUri: String,
    val clientId: String,
    val redirectUri: String?,
    val scopes: Set<String>,
    val state: String?,
    val additionalParameters: Map<String, String>,
) {
    fun toRequest(): OAuth2AuthorizationRequest =
        OAuth2AuthorizationRequest
            .authorizationCode()
            .authorizationUri(authorizationUri)
            .clientId(clientId)
            .redirectUri(redirectUri)
            .scopes(scopes)
            .state(state)
            .additionalParameters(additionalParameters)
            .build()

    companion object {
        fun of(request: OAuth2AuthorizationRequest) =
            McpAuthorizationRequest(
                authorizationUri = request.authorizationUri,
                clientId = request.clientId,
                redirectUri = request.redirectUri,
                scopes = request.scopes,
                state = request.state,
                additionalParameters = request.additionalParameters.mapValues { it.value.toString() },
            )
    }
}

/**
 * 동의를 기다리거나 코드 교환을 기다리는 인가 요청입니다. [id]는 동의 뒤 연결 ID(액세스 토큰의 `sid`)가 됩니다.
 * `state`와 인가 코드는 원문을 두지 않고, 찾을 때 받은 값의 해시를 키로 씁니다.
 */
data class McpPendingAuthorization(
    val id: String,
    val clientId: String,
    val memberId: Long,
    val request: McpAuthorizationRequest,
    val authorizedScopes: Set<String> = emptySet(),
    val stateHash: String? = null,
    val codeHash: String? = null,
    val codeIssuedAt: Instant? = null,
    val codeExpiresAt: Instant? = null,
)

/** 끝나지 않은 인가 요청을 Redis에 [TIME_TO_LIVE] 동안 둡니다. 동의하지 않고 떠난 요청은 저절로 사라집니다. */
@Repository
class McpPendingAuthorizations(
    private val redis: StringRedisTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    /** 동의 화면으로 보내기 전에 둡니다. 동의 제출은 [state]로 찾습니다. */
    fun awaitConsent(
        authorization: McpPendingAuthorization,
        state: String,
    ) {
        val pending = authorization.copy(stateHash = McpRedisKeys.sha256(state))
        redis.opsForValue().set(McpRedisKeys.pending(pending.id), json.writeValueAsString(pending), TIME_TO_LIVE)
        redis.opsForValue().set(McpRedisKeys.state(state), pending.id, TIME_TO_LIVE)
    }

    /** 동의를 받아 인가 코드를 냈습니다. 동의 대기 키는 지우고, 코드 교환은 [code]로 찾습니다. */
    fun awaitCodeExchange(
        authorization: McpPendingAuthorization,
        code: String,
        issuedAt: Instant,
        expiresAt: Instant,
    ) {
        val previous = find(authorization.id)
        val pending =
            authorization.copy(codeHash = McpRedisKeys.sha256(code), codeIssuedAt = issuedAt, codeExpiresAt = expiresAt, stateHash = null)
        val ttl = Duration.between(clock.instant(), expiresAt).coerceIn(Duration.ofSeconds(1), TIME_TO_LIVE)
        redis.opsForValue().set(McpRedisKeys.pending(pending.id), json.writeValueAsString(pending), TIME_TO_LIVE)
        redis.opsForValue().set(McpRedisKeys.code(code), pending.id, ttl)
        previous?.stateHash?.let { redis.delete(McpRedisKeys.stateHash(it)) }
    }

    fun find(id: String): McpPendingAuthorization? =
        redis.opsForValue().get(McpRedisKeys.pending(id))?.let { json.readValue(it, McpPendingAuthorization::class.java) }

    fun findByState(state: String): McpPendingAuthorization? =
        redis
            .opsForValue()
            .get(McpRedisKeys.state(state))
            ?.let(::find)
            ?.takeIf { it.stateHash == McpRedisKeys.sha256(state) }

    fun findByCode(code: String): McpPendingAuthorization? =
        redis
            .opsForValue()
            .get(McpRedisKeys.code(code))
            ?.let(::find)
            ?.takeIf { it.codeHash == McpRedisKeys.sha256(code) }

    fun delete(id: String) {
        val pending = find(id) ?: return
        redis.delete(
            listOfNotNull(
                McpRedisKeys.pending(id),
                pending.stateHash?.let(McpRedisKeys::stateHash),
                pending.codeHash?.let(McpRedisKeys::codeHash),
            ),
        )
    }

    companion object {
        /** 동의 화면에서 멈춘 요청을 지우기까지의 시간입니다. 인가 코드는 이보다 짧은 5분입니다. */
        val TIME_TO_LIVE: Duration = Duration.ofMinutes(10)
    }
}
