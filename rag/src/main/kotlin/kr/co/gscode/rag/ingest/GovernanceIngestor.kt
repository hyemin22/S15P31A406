package kr.co.gscode.rag.ingest

import kr.co.gscode.rag.document.GovernanceDocument
import kr.co.gscode.rag.embedding.RagEmbedder
import kr.co.gscode.rag.store.RagRepository
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionOperations

/**
 * 정책 문서를 DB에 맞춥니다. 배포 백엔드가 기동할 때 한 번 부릅니다.
 *
 * - 내용 해시와 임베딩 모델이 같은 문서는 건너뜁니다.
 * - 바뀌었거나 새 문서는 청크를 모두 다시 임베딩해 바꿉니다.
 * - 리소스에서 빠진 문서는 지웁니다.
 *
 * pod 여러 개가 함께 떠도 한 번만 바꾸도록, 트랜잭션 advisory lock 아래에서 다시 읽고 바꿉니다.
 * 먼저 끝낸 pod가 바꿨으면 뒤의 pod는 모두 같은 문서로 보고 건너뜁니다.
 */
class GovernanceIngestor(
    private val jdbc: NamedParameterJdbcTemplate,
    private val repository: RagRepository,
    private val embedder: RagEmbedder,
    private val transactions: TransactionOperations,
) {
    fun ingest(documents: List<GovernanceDocument>): IngestReport =
        checkNotNull(
            transactions.execute {
                jdbc.jdbcTemplate.execute("SELECT pg_advisory_xact_lock($LOCK_KEY)")
                val stored = repository.findDocumentStates()
                val changed =
                    documents.filter { document ->
                        val state = stored[document.id]
                        state == null || state.contentHash != document.contentHash || state.embeddingModel != embedder.modelName
                    }
                changed.forEach { document ->
                    val vectors = embedder.embedPassages(document.chunks.map { it.text })
                    repository.replaceDocument(document, vectors, embedder.modelName)
                }
                val removed = repository.deleteDocumentsExcept(documents.map { it.id })
                IngestReport(
                    updated = changed.map { it.id },
                    unchanged = documents.size - changed.size,
                    removed = removed,
                ).also { log.info("거버넌스 RAG 문서 수집: 갱신 {}, 그대로 {}, 삭제 {}", it.updated, it.unchanged, it.removed) }
            },
        )

    companion object {
        /** 거버넌스 RAG 문서 수집 전용 advisory lock 키("RAGD")입니다. 다른 기능의 키와 겹치지 않게 고정합니다. */
        const val LOCK_KEY = 1_380_009_796L
        private val log = LoggerFactory.getLogger(GovernanceIngestor::class.java)
    }
}

data class IngestReport(
    val updated: List<String>,
    val unchanged: Int,
    val removed: Int,
)
