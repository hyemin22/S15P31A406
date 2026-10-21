package kr.co.gscode.auth.mcp

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** AI 도구 연결 한 건입니다. [updatedAt]은 마지막으로 토큰을 갱신한 일시입니다. */
data class AgentClientConnection(
    val id: UUID,
    val memberId: Long,
    val tool: AiTool,
    val clientId: String,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
)

/** `agent_client_connection` 테이블입니다. 토큰과 그 버전은 두지 않습니다(버전은 [McpTokenVersions]). */
@Repository
class AgentClientConnectionRepository(
    private val jdbc: JdbcTemplate,
) {
    fun insert(
        id: UUID,
        memberId: Long,
        tool: AiTool,
        clientId: String,
        now: Instant,
    ) {
        jdbc.update(
            """
            INSERT INTO agent_client_connection (agent_client_connection_id, member_id, tool, client_id, created_at, updated_at)
            VALUES (?, ?, ?::ai_tool, ?, ?, ?)
            """.trimIndent(),
            id,
            memberId,
            tool.name,
            clientId,
            Timestamp.from(now),
            Timestamp.from(now),
        )
    }

    fun find(id: UUID): AgentClientConnection? = jdbc.query("$SELECT WHERE agent_client_connection_id = ?", ::map, id).singleOrNull()

    fun findByMember(memberId: Long): List<AgentClientConnection> =
        jdbc.query("$SELECT WHERE member_id = ? ORDER BY updated_at DESC, agent_client_connection_id", ::map, memberId)

    fun touch(
        id: UUID,
        now: Instant,
    ): Boolean =
        jdbc.update("UPDATE agent_client_connection SET updated_at = ? WHERE agent_client_connection_id = ?", Timestamp.from(now), id) > 0

    fun delete(id: UUID): Boolean = jdbc.update("DELETE FROM agent_client_connection WHERE agent_client_connection_id = ?", id) > 0

    fun delete(
        memberId: Long,
        id: UUID,
    ): Boolean = jdbc.update("DELETE FROM agent_client_connection WHERE agent_client_connection_id = ? AND member_id = ?", id, memberId) > 0

    /** 회원의 연결을 모두 지우고 지운 연결 ID를 돌려줍니다. */
    fun deleteByMember(memberId: Long): List<UUID> =
        jdbc
            .queryForList(
                "DELETE FROM agent_client_connection WHERE member_id = ? RETURNING agent_client_connection_id",
                UUID::class.java,
                memberId,
            ).filterNotNull()

    /** [before]보다 전에 마지막으로 갱신한 연결을 지우고 지운 연결 ID를 돌려줍니다. 같은 조건의 삭제라 여러 파드가 함께 돌려도 됩니다. */
    fun deleteIdle(before: Instant): List<UUID> =
        jdbc
            .queryForList(
                "DELETE FROM agent_client_connection WHERE updated_at < ? RETURNING agent_client_connection_id",
                UUID::class.java,
                Timestamp.from(before),
            ).filterNotNull()

    private fun map(
        rs: ResultSet,
        @Suppress("UNUSED_PARAMETER") row: Int,
    ) = AgentClientConnection(
        id = rs.getObject("agent_client_connection_id", UUID::class.java),
        memberId = rs.getLong("member_id"),
        tool = AiTool.valueOf(rs.getString("tool")),
        clientId = rs.getString("client_id"),
        createdAt = rs.kst("created_at"),
        updatedAt = rs.kst("updated_at"),
    )

    private companion object {
        const val SELECT =
            "SELECT agent_client_connection_id, member_id, tool, client_id, created_at, updated_at FROM agent_client_connection"
    }
}

/** 다른 API처럼 일시를 한국 시간대 오프셋(+09:00)으로 응답합니다. */
private fun ResultSet.kst(column: String): OffsetDateTime =
    getObject(column, OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.ofHours(9))
