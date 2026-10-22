package kr.co.gscode.auth.mcp

import java.security.MessageDigest

/**
 * MCP 연결이 Redis에 두는 값의 키입니다. DB에는 연결(`agent_client_connection`)만 두고, 나머지는 수명이 정해진 Redis 값입니다.
 * - `client:<client_id>`: 도구 등록(쓰지 않으면 7일 뒤 사라짐)
 * - `pending:<id>`, `state:<해시>`, `code:<해시>`: 동의를 기다리거나 코드 교환을 기다리는 인가 요청(10분)
 * - `version:<연결 ID>`: 리프레시 토큰 버전(쓰지 않으면 7일 뒤 사라짐)
 *
 * `state`와 인가 코드는 원문 대신 SHA-256 해시를 키로 씁니다.
 */
internal object McpRedisKeys {
    private const val PREFIX = "auth:mcp:"

    fun client(clientId: String) = "${PREFIX}client:$clientId"

    fun pending(id: String) = "${PREFIX}pending:$id"

    fun state(state: String) = stateHash(sha256(state))

    fun stateHash(hash: String) = "${PREFIX}state:$hash"

    fun code(code: String) = codeHash(sha256(code))

    fun codeHash(hash: String) = "${PREFIX}code:$hash"

    fun version(connectionId: String) = "${PREFIX}version:$connectionId"

    fun sha256(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
