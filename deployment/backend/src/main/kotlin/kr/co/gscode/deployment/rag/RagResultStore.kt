package kr.co.gscode.deployment.rag

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper

/**
 * 공개 요청의 거버넌스 RAG 결과(`publish_request.rag_result`, jsonb)를 읽고 씁니다(ADR 0047 결정 5).
 * 엔티티([kr.co.gscode.deployment.publish.domain.PublishRequest])에 매핑하지 않고 이 컬럼만 JDBC로 다룹니다.
 * 결과는 공개 요청을 저장하는 트랜잭션 안에서 한 번 쓰고 바꾸지 않습니다.
 */
@Repository
class RagResultStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val json: JsonMapper,
) {
    fun save(
        publishRequestId: Long,
        result: RagResult,
    ) {
        jdbc.update(
            "UPDATE publish_request SET rag_result = CAST(:result AS jsonb) WHERE publish_request_id = :id",
            mapOf("id" to publishRequestId, "result" to json.writeValueAsString(result)),
        )
    }

    /** RAG가 꺼진 서버에서 받은 요청이면 null입니다. */
    fun find(publishRequestId: Long): RagResult? =
        jdbc
            .query(
                "SELECT rag_result::text FROM publish_request WHERE publish_request_id = :id AND rag_result IS NOT NULL",
                mapOf("id" to publishRequestId),
            ) { rs, _ -> rs.getString(1) }
            .firstOrNull()
            ?.let { json.readValue(it, RagResult::class.java) }
}
