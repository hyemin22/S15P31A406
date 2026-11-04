package kr.co.gscode.rag.store

import kr.co.gscode.rag.document.GovernanceDocument
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import java.sql.ResultSet

/**
 * 정책 문서 청크와 벡터(`rag_chunk`)를 읽고 씁니다. 테이블은 Spring AI vector_store처럼 원문·메타데이터(jsonb)·벡터만 두고,
 * 문서 ID·제목·출처·내용 해시·임베딩 모델 같은 문서 단위 정보도 청크마다 메타데이터에 둡니다(ADR 0044).
 * 벡터는 pgvector의 문자열 표현(`[0.1,0.2,…]`)으로 주고받습니다. 문서를 바꿀 때는 그 문서의 청크를 모두 지우고 다시 넣습니다.
 */
class RagRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /** 문서 ID → (내용 해시, 임베딩 모델)입니다. 같은 문서의 청크는 모두 같은 값을 가집니다. */
    fun findDocumentStates(): Map<String, StoredDocumentState> =
        jdbc
            .query(
                """
                SELECT DISTINCT metadata->>'documentId' AS document_id, metadata->>'contentHash' AS content_hash,
                       metadata->>'embeddingModel' AS embedding_model
                FROM rag_chunk
                """.trimIndent(),
                emptyMap<String, Any>(),
            ) { rs, _ ->
                rs.getString("document_id") to StoredDocumentState(rs.getString("content_hash"), rs.getString("embedding_model"))
            }.toMap()

    /** 문서의 청크를 모두 지우고 새로 넣습니다. 호출하는 쪽이 트랜잭션을 엽니다. */
    fun replaceDocument(
        document: GovernanceDocument,
        vectors: List<FloatArray>,
        embeddingModel: String,
    ) {
        require(vectors.size == document.chunks.size) { "청크와 벡터 수가 다릅니다." }
        deleteDocuments(listOf(document.id))
        jdbc.batchUpdate(
            """
            INSERT INTO rag_chunk (content, metadata, embedding)
            VALUES (
              :content,
              jsonb_build_object(
                'documentId', CAST(:documentId AS text), 'seq', CAST(:seq AS integer),
                'documentTitle', CAST(:title AS text), 'source', CAST(:source AS text),
                'contentHash', CAST(:hash AS text), 'embeddingModel', CAST(:model AS text),
                'heading', CAST(:heading AS text), 'platformHandled', CAST(:platformHandled AS boolean)
              ),
              CAST(:embedding AS vector)
            )
            """.trimIndent(),
            document.chunks
                .zip(vectors)
                .map { (chunk, vector) ->
                    mapOf(
                        "content" to chunk.text,
                        "documentId" to document.id,
                        "seq" to chunk.seq,
                        "title" to document.title,
                        "source" to document.source,
                        "hash" to document.contentHash,
                        "model" to embeddingModel,
                        "heading" to chunk.heading,
                        "platformHandled" to chunk.platformHandled,
                        "embedding" to vector.toPgVector(),
                    )
                }.toTypedArray(),
        )
    }

    /** 리소스에서 빠진 문서의 청크를 지우고, 지운 문서 수를 돌려줍니다. */
    fun deleteDocumentsExcept(ids: Collection<String>): Int {
        val removed = findDocumentStates().keys - ids.toSet()
        deleteDocuments(removed)
        return removed.size
    }

    /** [query]와 코사인 유사도가 높은 순으로 [limit]개를 찾습니다. `<=>`는 pgvector의 코사인 거리이며 유사도는 1 - 거리입니다. */
    fun searchSimilar(
        query: FloatArray,
        limit: Int,
    ): List<PolicyChunk> =
        jdbc.query(
            """
            SELECT chunk_id, content, metadata->>'documentId' AS document_id, metadata->>'documentTitle' AS document_title,
                   metadata->>'source' AS source, metadata->>'heading' AS heading,
                   (metadata->>'platformHandled')::boolean AS platform_handled,
                   1 - (embedding <=> CAST(:query AS vector)) AS score
            FROM rag_chunk
            ORDER BY embedding <=> CAST(:query AS vector), chunk_id
            LIMIT :limit
            """.trimIndent(),
            mapOf("query" to query.toPgVector(), "limit" to limit),
        ) { rs, _ -> rs.toChunk() }

    /** 검토에 쓴 문서 버전(문서 ID → 내용 해시)입니다. */
    fun documentVersions(): Map<String, String> = findDocumentStates().mapValues { it.value.contentHash }

    fun countChunks(): Long = jdbc.queryForObject("SELECT count(*) FROM rag_chunk", emptyMap<String, Any>(), Long::class.java) ?: 0

    private fun deleteDocuments(ids: Collection<String>) {
        if (ids.isEmpty()) return
        jdbc.update("DELETE FROM rag_chunk WHERE metadata->>'documentId' IN (:ids)", mapOf("ids" to ids))
    }

    private fun ResultSet.toChunk() =
        PolicyChunk(
            chunkId = getLong("chunk_id"),
            documentId = getString("document_id"),
            documentTitle = getString("document_title"),
            source = getString("source"),
            heading = getString("heading"),
            content = getString("content"),
            platformHandled = getBoolean("platform_handled"),
            score = getDouble("score"),
        )
}

data class StoredDocumentState(
    val contentHash: String,
    val embeddingModel: String,
)

/** 검색 결과 하나입니다. [score]는 코사인 유사도(1에 가까울수록 비슷함)입니다. */
data class PolicyChunk(
    val chunkId: Long,
    val documentId: String,
    val documentTitle: String,
    val source: String,
    val heading: String,
    val content: String,
    val platformHandled: Boolean,
    val score: Double,
)

internal fun FloatArray.toPgVector(): String = joinToString(",", "[", "]")
